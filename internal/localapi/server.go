package localapi

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/Mag1cFall/AIStudio2API/companion/internal/core"
)

const (
	maxBody            = 8 << 20
	offlineTimeout     = 30 * time.Second
	onlineIdleTimeout  = 180 * time.Second
	onlineTotalTimeout = 15 * time.Minute
)

var (
	ErrInvalidSettings    = errors.New("invalid local endpoint or pairing token")
	ErrPortUnavailable    = errors.New("local port unavailable")
	ErrCoreInitialization = errors.New("offline core initialization failed")
)

type Options struct {
	FixtureSessionExpiry int64
	Runtime              core.RuntimeConfig
	Scheduler            SchedulerConfig
	HistoryLimit         int
	RecoveryDebounce     time.Duration
	Update               UpdateConfig
	OnAccountChange      func(AccountSnapshot)
	OnEvent              func(ControlEvent) // Called in sequence order, so callbacks should return promptly.
}

type Service struct {
	netMu      sync.RWMutex
	listener   net.Listener
	server     *http.Server
	listenAddr string
	listenPort int
	serveDone  chan struct{}
	draining   sync.WaitGroup

	engine          core.Generator
	startedAt       time.Time
	lifetime        context.Context
	cancel          context.CancelFunc
	stop            func()
	key             [sha256.Size]byte
	scheduler       *requestScheduler
	history         *requestHistoryStore
	models          *modelRegistry
	recovery        *recoveryCoordinator
	updater         *updateManager
	stateMu         sync.RWMutex
	lifecycleState  ServiceState
	lifecycleReason string
	eventMu         sync.Mutex
	eventSeq        atomic.Uint64
	droppedEvents   atomic.Uint64
	diagMu          sync.Mutex
	diag            Diagnostic
	session         fixtureSession
	account         managedAccount
	configMu        sync.RWMutex
	runtimeCfg      core.RuntimeConfig
	onEvent         func(ControlEvent)
}

func Start(address, token string) (*Service, error) {
	return startWithOptions(address, token, core.New, Options{})
}

func StartWithFixtureSession(address, token string, expiresAtMillis int64) (*Service, error) {
	return startWithOptions(address, token, core.New, Options{FixtureSessionExpiry: expiresAtMillis})
}

func StartWithOptions(address, token string, opts Options) (*Service, error) {
	return startWithOptions(address, token, core.New, opts)
}

func start(address, token string, factory func() (core.Generator, error)) (*Service, error) {
	return startWithOptions(address, token, factory, Options{})
}

func validateLoopbackListen(address string) (int, error) {
	host, portStr, err := net.SplitHostPort(address)
	if err != nil || host != "127.0.0.1" {
		return 0, ErrInvalidSettings
	}
	port, err := strconv.Atoi(portStr)
	if err != nil || port < 0 || port > 65535 {
		return 0, ErrInvalidSettings
	}
	return port, nil
}

// ValidateCustomPort validates a user-chosen local listen port (1024-65535).
func ValidateCustomPort(port int) error {
	if port < 1024 || port > 65535 {
		return ErrInvalidSettings
	}
	return nil
}

func startWithOptions(address, token string, factory func() (core.Generator, error), opts Options) (*Service, error) {
	if _, err := validateLoopbackListen(address); err != nil || !core.ValidToken(token) {
		return nil, ErrInvalidSettings
	}
	if _, err := core.ResolveRuntimeProxy(opts.Runtime); err != nil {
		return nil, err
	}
	listener, err := net.Listen("tcp4", address)
	if err != nil {
		return nil, ErrPortUnavailable
	}
	engine, err := factory()
	if err != nil {
		_ = listener.Close()
		return nil, ErrCoreInitialization
	}
	ctx, cancel := context.WithCancel(context.Background())
	boundAddr := listener.Addr().String()
	boundPort := listener.Addr().(*net.TCPAddr).Port

	diag := IdleDiagnostics()
	diag.State = "running"
	diag.Engine = engine.Name()
	diag.Cleanup = "ready"
	diag.ListenPort = boundPort
	diag.BaseURL = "http://" + boundAddr + "/v1"
	diag.SpiderMonkey = "not_in_build"
	if core.HasSpiderMonkey && diag.Engine == core.EngineName {
		diag.SpiderMonkey = "initialized"
	}

	schedCfg := opts.Scheduler
	if schedCfg.MaxQueueSize == 0 && schedCfg.QueueTimeout == 0 {
		schedCfg = DefaultSchedulerConfig()
	}

	s := &Service{
		listener:       listener,
		listenAddr:     boundAddr,
		listenPort:     boundPort,
		serveDone:      make(chan struct{}),
		engine:         engine,
		startedAt:      time.Now(),
		lifetime:       ctx,
		cancel:         cancel,
		key:            sha256.Sum256([]byte(token)),
		lifecycleState: StateRunning,
		diag:           diag,
		runtimeCfg:     opts.Runtime,
		onEvent:        opts.OnEvent,
		history:        newRequestHistoryStore(opts.HistoryLimit),
	}
	s.recovery = newRecoveryCoordinator(s, opts.RecoveryDebounce)
	s.updater = newUpdateManager(s, opts.Update)
	s.scheduler = newRequestScheduler(schedCfg, func(QueueSnapshot) {
		s.emitEvent(ControlEvent{
			Type:        EventQueueStateChanged,
			TimestampMs: time.Now().UnixMilli(),
		})
	})
	s.models = newModelRegistry(func(accountID string, records []ModelRecord) {
		s.emitEvent(ControlEvent{
			Type:        EventModelStateChanged,
			TimestampMs: time.Now().UnixMilli(),
			Payload: map[string]any{
				"account_id": accountID,
				"models":     records,
			},
		})
	})
	s.account.onChange = opts.OnAccountChange
	s.server = s.newHTTPServer(ctx)
	s.stop = sync.OnceFunc(s.stopAndDrain)
	s.SetFixtureSession(opts.FixtureSessionExpiry)

	done := s.serveDone
	srv := s.server
	go func() { defer close(done); _ = srv.Serve(listener) }()
	s.emitEvent(ControlEvent{
		Type:        EventServiceStateChanged,
		TimestampMs: time.Now().UnixMilli(),
		Payload: map[string]any{
			"state":       "running",
			"base_url":    s.BaseURL(),
			"listen_port": boundPort,
		},
	})
	return s, nil
}

func (s *Service) newHTTPServer(ctx context.Context) *http.Server {
	return &http.Server{
		Handler:           s,
		ReadHeaderTimeout: 3 * time.Second,
		ReadTimeout:       30 * time.Second,
		IdleTimeout:       30 * time.Second,
		MaxHeaderBytes:    16 << 10,
		BaseContext:       func(net.Listener) context.Context { return ctx },
	}
}

func (s *Service) currentAddr() string {
	s.netMu.RLock()
	defer s.netMu.RUnlock()
	return s.listenAddr
}

func (s *Service) Port() int {
	s.netMu.RLock()
	defer s.netMu.RUnlock()
	return s.listenPort
}

func (s *Service) BaseURL() string {
	return "http://" + s.currentAddr() + "/v1"
}

func (s *Service) Stop() { s.stop() }

func (s *Service) LifecycleState() ServiceState {
	s.stateMu.RLock()
	defer s.stateMu.RUnlock()
	if s.lifecycleState == "" {
		return StateNotStarted
	}
	return s.lifecycleState
}

func (s *Service) setLifecycleState(next ServiceState, reason string) {
	s.stateMu.Lock()
	prev := s.lifecycleState
	prevReason := s.lifecycleReason
	if prev == StateStopped && next != StateStopped {
		s.stateMu.Unlock()
		return
	}
	if prev == StateStopping && next != StateStopping && next != StateStopped {
		s.stateMu.Unlock()
		return
	}
	s.lifecycleState = next
	s.lifecycleReason = reason
	s.stateMu.Unlock()

	s.diagMu.Lock()
	s.diag.State = string(next)
	s.diag.ServiceState = next
	s.diagMu.Unlock()
	if s.recovery != nil {
		s.recovery.SetServiceState(next)
	}
	if prev != next || prevReason != reason {
		s.emitEvent(ControlEvent{
			Type:        EventServiceStateChanged,
			TimestampMs: time.Now().UnixMilli(),
			Payload: map[string]any{
				"state":       string(next),
				"reason":      reason,
				"base_url":    s.BaseURL(),
				"listen_port": s.Port(),
			},
		})
	}
}

func (s *Service) NotifyNetworkChange(reason string, available *bool, systemProxyHint *string, forceRebuild bool) RecoverySnapshot {
	if s.recovery == nil {
		return RecoverySnapshot{State: s.LifecycleState(), NetworkAvailable: true}
	}
	return s.recovery.Trigger(reason, available, systemProxyHint, forceRebuild)
}

func (s *Service) RecoverNow(reason string, forceRebuild bool) RecoverySnapshot {
	avail := true
	return s.NotifyNetworkChange(reason, &avail, nil, forceRebuild)
}

func (s *Service) RecoverySnapshot() RecoverySnapshot {
	if s.recovery == nil {
		return RecoverySnapshot{State: s.LifecycleState(), NetworkAvailable: true}
	}
	return s.recovery.Snapshot()
}

func (s *Service) RecordDroppedEvents(n uint64) {
	if n > 0 {
		s.droppedEvents.Add(n)
	}
}

func (s *Service) EventStreamStatus() map[string]any {
	dropped := s.droppedEvents.Load()
	return map[string]any{
		"latest_seq":      s.eventSeq.Load(),
		"dropped_events":  dropped,
		"resync_required": dropped > 0,
	}
}

func (s *Service) UpdateStatus() UpdateStatusSnapshot {
	if s.updater == nil {
		return UpdateStatusSnapshot{State: UpdateStateIdle, CurrentVersion: core.Version}
	}
	return s.updater.Snapshot()
}

func (s *Service) CheckForUpdates(ctx context.Context, channel UpdateChannel, platform string) (UpdateStatusSnapshot, error) {
	if s.updater == nil {
		return UpdateStatusSnapshot{State: UpdateStateFailed, ErrorCode: "update_check_failed"}, errors.New("updater unavailable")
	}
	return s.updater.Check(ctx, channel, platform)
}

func (s *Service) StartUpdateDownload(destDir, url, assetName, expectedSHA256 string) (UpdateStatusSnapshot, error) {
	if s.updater == nil {
		return UpdateStatusSnapshot{State: UpdateStateFailed, ErrorCode: "update_download_failed"}, errors.New("updater unavailable")
	}
	return s.updater.StartDownload(destDir, url, assetName, expectedSHA256)
}

func (s *Service) CancelUpdateDownload() UpdateStatusSnapshot {
	if s.updater == nil {
		return UpdateStatusSnapshot{State: UpdateStateIdle}
	}
	return s.updater.CancelDownload()
}

func (s *Service) ConfigureUpdates(cfg UpdateConfig) UpdateStatusSnapshot {
	if s.updater == nil {
		return UpdateStatusSnapshot{State: UpdateStateIdle}
	}
	return s.updater.UpdateConfig(cfg)
}

// RebindPort atomically moves the loopback HTTP listener to 127.0.0.1:port.
// If the target port is invalid or occupied, the existing listener continues
// serving without interruption (automatic rollback) and an error is returned.
func (s *Service) RebindPort(port int) error {
	if err := ValidateCustomPort(port); err != nil {
		return err
	}
	s.netMu.Lock()
	if s.lifetime.Err() != nil {
		s.netMu.Unlock()
		return ErrServiceStopping
	}
	if s.listenPort == port {
		s.netMu.Unlock()
		return nil
	}
	target := fmt.Sprintf("127.0.0.1:%d", port)
	nextListener, err := net.Listen("tcp4", target)
	if err != nil {
		s.netMu.Unlock()
		return ErrPortUnavailable
	}
	prevServer := s.server
	prevListener := s.listener
	prevDone := s.serveDone

	nextServer := s.newHTTPServer(s.lifetime)
	nextDone := make(chan struct{})
	s.listener = nextListener
	s.server = nextServer
	s.listenAddr = nextListener.Addr().String()
	s.listenPort = nextListener.Addr().(*net.TCPAddr).Port
	s.serveDone = nextDone
	newBaseURL := "http://" + s.listenAddr + "/v1"
	newPort := s.listenPort
	s.diagMu.Lock()
	s.diag.ListenPort = newPort
	s.diag.BaseURL = newBaseURL
	s.diagMu.Unlock()
	s.draining.Add(1)
	_ = prevListener.Close()
	s.netMu.Unlock()

	go func() { defer close(nextDone); _ = nextServer.Serve(nextListener) }()

	// Gracefully close previous listener/server without interrupting active handlers.
	go func() {
		defer s.draining.Done()
		if err := prevServer.Shutdown(s.lifetime); err != nil {
			_ = prevServer.Close()
		}
		<-prevDone
	}()

	s.emitEvent(ControlEvent{
		Type:        EventConfigChanged,
		TimestampMs: time.Now().UnixMilli(),
		Payload: map[string]any{
			"listen_port":             newPort,
			"base_url":                newBaseURL,
			"reconfigure_client_hint": true,
		},
	})
	return nil
}

func (s *Service) currentRuntimeConfig() core.RuntimeConfig {
	s.configMu.RLock()
	defer s.configMu.RUnlock()
	return s.runtimeCfg
}

// UpdateProxyConfig validates and saves the runtime proxy settings.
func (s *Service) UpdateProxyConfig(cfg core.ProxyConfig) (core.RedactedProxyConfig, error) {
	if err := core.ValidateProxyConfig(cfg); err != nil {
		return core.RedactedProxyConfig{}, err
	}
	normalized := cfg.Normalized()
	s.configMu.Lock()
	s.runtimeCfg.ProxyConfig = normalized
	s.runtimeCfg.Proxy = ""
	s.configMu.Unlock()

	redacted := core.RedactProxyConfig(normalized)
	if s.recovery != nil {
		s.recovery.SyncProxyApplied(redacted.RedactedEndpoint)
	}
	s.emitEvent(ControlEvent{
		Type:        EventConfigChanged,
		TimestampMs: time.Now().UnixMilli(),
		Payload: map[string]any{
			"proxy": redacted,
		},
	})
	return redacted, nil
}

func (s *Service) ProxySnapshot() core.RedactedProxyConfig {
	return core.RedactProxyConfig(effectiveProxyConfig(s.currentRuntimeConfig()))
}

func (s *Service) SchedulerSnapshot() QueueSnapshot {
	if s.scheduler == nil {
		return QueueSnapshot{}
	}
	return s.scheduler.Snapshot()
}

func (s *Service) UpdateSchedulerConfig(cfg SchedulerConfig) QueueSnapshot {
	if s.scheduler == nil {
		return QueueSnapshot{}
	}
	s.scheduler.UpdateConfig(cfg)
	snap := s.scheduler.Snapshot()
	s.emitEvent(ControlEvent{
		Type:        EventConfigChanged,
		TimestampMs: time.Now().UnixMilli(),
		Payload: map[string]any{
			"scheduler": snap,
		},
	})
	return snap
}

func (s *Service) CancelActiveRequest() bool {
	if s.scheduler == nil {
		return false
	}
	return s.scheduler.CancelActive()
}

func (s *Service) CancelQueuedRequest(requestID string) int {
	if s.scheduler == nil {
		return 0
	}
	return s.scheduler.CancelQueued(requestID)
}

func (s *Service) ModelRecords(accountID string) []ModelRecord {
	if s.models == nil {
		return []ModelRecord{}
	}
	if accountID == "" {
		accountID = s.AccountInfo().AccountID
	}
	if accountID == "" {
		return []ModelRecord{}
	}
	return s.models.List(accountID, time.Now())
}

func (s *Service) SetModelHidden(accountID, modelID string, hidden bool) bool {
	if s.models == nil {
		return false
	}
	if accountID == "" {
		accountID = s.AccountInfo().AccountID
	}
	if accountID == "" {
		return false
	}
	return s.models.SetHidden(accountID, modelID, hidden, time.Now())
}

func (s *Service) ResetModelStates(accountID string, includeHidden bool) []ModelRecord {
	if s.models == nil {
		return []ModelRecord{}
	}
	if accountID == "" {
		accountID = s.AccountInfo().AccountID
	}
	if accountID == "" {
		return []ModelRecord{}
	}
	return s.models.ResetStates(accountID, includeHidden, time.Now())
}

func (s *Service) RequestHistory(limit int) []RequestHistoryEntry {
	if s.history == nil {
		return []RequestHistoryEntry{}
	}
	return s.history.List(limit)
}

func (s *Service) ClearRequestHistory() {
	if s.history != nil {
		s.history.Clear()
	}
}

func (s *Service) stopAndDrain() {
	s.stateMu.Lock()
	s.lifecycleState = StateStopping
	s.lifecycleReason = "user_stop"
	s.stateMu.Unlock()

	s.diagMu.Lock()
	s.diag.State = "stopping"
	s.diag.ServiceState = StateStopping
	s.diag.Cleanup = "stopping"
	s.diagMu.Unlock()

	s.cancel()
	if s.updater != nil {
		s.updater.Shutdown()
	}
	if s.recovery != nil {
		s.recovery.Shutdown()
	}
	// Shutdown scheduler first: rejects queued requests, cancels active, waits for drain.
	if s.scheduler != nil {
		s.scheduler.Shutdown()
	}
	s.ClearAccount()

	s.netMu.RLock()
	listener := s.listener
	srv := s.server
	done := s.serveDone
	s.netMu.RUnlock()

	_ = listener.Close()
	s.engine.Close()
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	if err := srv.Shutdown(ctx); err != nil {
		_ = srv.Close()
	}
	<-done
	s.draining.Wait()

	s.stateMu.Lock()
	s.lifecycleState = StateStopped
	s.lifecycleReason = ""
	s.stateMu.Unlock()

	s.diagMu.Lock()
	s.diag.State = "stopped"
	s.diag.ServiceState = StateStopped
	s.diag.Cleanup = "engine_released"
	s.diag.Active = false
	if s.diag.SpiderMonkey == "initialized" {
		s.diag.SpiderMonkey = "context_closed"
	}
	s.diagMu.Unlock()

	s.emitEvent(ControlEvent{
		Type:        EventServiceStateChanged,
		TimestampMs: time.Now().UnixMilli(),
		Payload: map[string]any{
			"state": "stopped",
		},
	})
}

func (s *Service) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	if r.Host != s.currentAddr() {
		writeError(w, http.StatusForbidden, "host_forbidden", "Use the companion endpoint shown in the app.")
		return
	}
	if r.URL.Path == "/health" {
		s.health(w, r)
		return
	}
	auth := r.Header.Get("Authorization")
	provided, bearer := strings.CutPrefix(auth, "Bearer ")
	hash := sha256.Sum256([]byte(provided))
	keyOK := subtle.ConstantTimeCompare(hash[:], s.key[:]) == 1
	if r.Header.Get("Origin") != "" || !bearer || !keyOK || !core.ValidToken(provided) {
		w.Header().Set("WWW-Authenticate", "Bearer")
		writeError(w, http.StatusUnauthorized, "unauthorized", "Use the companion pairing key.")
		return
	}
	switch {
	case r.Method == http.MethodGet && r.URL.Path == "/v1/diagnostics":
		writeJSON(w, http.StatusOK, s.Diagnostics())
	case r.Method == http.MethodGet && r.URL.Path == "/v1/models":
		s.listModels(w)
	case r.Method == http.MethodPost && r.URL.Path == "/v1/chat/completions":
		s.chat(w, r)
	default:
		writeError(w, http.StatusNotFound, "not_found", "Available routes are /v1/models and /v1/chat/completions.")
	}
}

func (s *Service) listModels(w http.ResponseWriter) {
	accountModels := s.accountModels()
	models := make([]map[string]string, 0, len(accountModels)+2)
	// List online Google models first so tavern dropdowns show real models at the top.
	for _, m := range accountModels {
		if m.OwnedBy == "google" {
			models = append(models, map[string]string{"id": m.ID, "object": "model", "owned_by": m.OwnedBy})
		}
	}
	models = append(models, map[string]string{"id": core.Model, "object": "model", "owned_by": "local-fixture"})
	if s.fixtureSessionContext() != nil {
		models = append(models, map[string]string{"id": core.SessionFixtureModel, "object": "model", "owned_by": "local-fixture"})
	}
	for _, m := range accountModels {
		if m.OwnedBy != "google" {
			models = append(models, map[string]string{"id": m.ID, "object": "model", "owned_by": m.OwnedBy})
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"object": "list", "data": models})
}

func (s *Service) health(w http.ResponseWriter, r *http.Request) {
	w.Header().Add("Vary", "Origin")
	if origin := r.Header.Get("Origin"); origin != "" {
		u, err := url.Parse(origin)
		if err != nil || u.Scheme != "http" && u.Scheme != "https" ||
			u.Hostname() != "127.0.0.1" && u.Hostname() != "localhost" && u.Hostname() != "::1" ||
			u.User != nil || u.Path != "" || u.RawQuery != "" || u.Fragment != "" {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		w.Header().Set("Access-Control-Allow-Origin", origin)
	}
	if r.Method == http.MethodOptions && r.Header.Get("Access-Control-Request-Method") == http.MethodGet {
		w.Header().Set("Access-Control-Allow-Methods", "GET")
		w.WriteHeader(http.StatusNoContent)
		return
	}
	if r.Method != http.MethodGet {
		w.Header().Set("Allow", "GET, OPTIONS")
		w.WriteHeader(http.StatusMethodNotAllowed)
		return
	}
	acct := s.AccountInfo()
	mode := "offline-fixture"
	onlineModels := 0
	if acct.Online {
		mode = "online"
		onlineModels = acct.ModelCount
	}
	q := s.SchedulerSnapshot()
	writeJSON(w, http.StatusOK, map[string]any{
		"service":              "ais-companion",
		"version":              core.Version,
		"mode":                 mode,
		"service_state":        string(s.LifecycleState()),
		"protocol":             1,
		"engine":               s.engine.Name(),
		"base_url":             s.BaseURL(),
		"listen_port":          s.Port(),
		"account_id":           acct.AccountID,
		"account_state":        string(acct.State),
		"account_device_bound": acct.DeviceBound,
		"online_models":        onlineModels,
		"queue_running":        q.Running,
		"queue_waiting":        q.Queued,
		"queue_capacity":       q.MaxQueueSize,
	})
}

func newLocalRequestID() string {
	var raw [6]byte
	_, _ = rand.Read(raw[:])
	return "req-" + hex.EncodeToString(raw[:])
}

func classifyRequestType(stream bool, opts core.GenerateOptions) string {
	prefix := "chat"
	if len(opts.Tools) > 0 {
		prefix = "chat_tools"
	} else if opts.ResponseFormat != nil && opts.ResponseFormat.Type != "" && opts.ResponseFormat.Type != "text" {
		prefix = "chat_structured"
	}
	if stream {
		return prefix + "_stream"
	}
	return prefix + "_sync"
}

func (s *Service) chat(w http.ResponseWriter, r *http.Request) {
	reqStart := time.Now()
	reqID := newLocalRequestID()
	code := "cancelled"
	statusLabel := "cancelled"
	finishReason := ""
	var (
		lease       *Lease
		bound       *accountBinding
		boundAdded  bool
		accountID   string
		modelID     string
		reqType     = "chat_sync"
		queueWaitMs int64
		firstByteMs int64 = -1
		usage       *core.Usage
		retryInfo   *core.RetryTelemetry
	)

	defer func() {
		if bound != nil && boundAdded {
			bound.requests.Done()
		}
		hadLease := lease != nil
		if lease != nil {
			releaseStatus := "completed"
			if code == "cancelled" || code == "account_session_ended" || code == "fixture_session_ended" {
				releaseStatus = "cancelled"
			}
			lease.Release(releaseStatus)
		}
		if code == "" && bound != nil && bound.runtime.Online() {
			s.clearStaleAccountError(bound.accountID)
		}
		if retryInfo != nil {
			retryInfo.FinalErrorCode = code
			s.diagMu.Lock()
			rCopy := *retryInfo
			s.diag.LastRetry = &rCopy
			s.diagMu.Unlock()
		}
		s.recordCompletion(code, hadLease)
		if s.history != nil {
			entry := RequestHistoryEntry{
				RequestID:    reqID,
				TimestampMs:  reqStart.UnixMilli(),
				ModelID:      modelID,
				AccountID:    accountID,
				RequestType:  reqType,
				QueueWaitMs:  queueWaitMs,
				FirstByteMs:  firstByteMs,
				TotalMs:      time.Since(reqStart).Milliseconds(),
				Status:       statusLabel,
				FinishReason: finishReason,
				ErrorCode:    code,
				UsageSource:  string(core.UsageSourceUnavailable),
			}
			if retryInfo != nil {
				entry.RawErrorCategory = retryInfo.RawErrorCategory
				entry.Retried = retryInfo.Retried
				entry.Attempts = retryInfo.Attempts
				entry.RecoveryOutcome = retryInfo.RecoveryOutcome
			}
			if code == "" {
				entry.Status = "completed"
				entry.ErrorCode = ""
			}
			if usage != nil {
				entry.UsageSource = core.NormalizeUsageSource(usage.Source)
				if entry.UsageSource != string(core.UsageSourceUnavailable) {
					entry.PromptTokens = usage.PromptTokens
					entry.CompletionTokens = usage.CompletionTokens
					entry.TotalTokens = usage.TotalTokens
					entry.ReasoningTokens = usage.ReasoningTokens
					entry.CachedTokens = usage.CachedTokens
				}
			}
			s.history.Add(entry)
		}
	}()

	r.Body = http.MaxBytesReader(w, r.Body, maxBody)
	defer r.Body.Close()
	decoder := json.NewDecoder(r.Body)
	var input chatRequest
	err := decoder.Decode(&input)
	if err == nil {
		err = decoder.Decode(new(json.RawMessage))
		if err == io.EOF {
			err = nil
		} else if err == nil {
			err = errors.New("extra data")
		}
	}
	if err != nil {
		var limit *http.MaxBytesError
		if errors.As(err, &limit) {
			code = "body_too_large"
			statusLabel = "failed"
			writeError(w, http.StatusRequestEntityTooLarge, code, "The request exceeds 8 MiB.")
			return
		}
		if r.Context().Err() != nil {
			return
		}
		code = "invalid_json"
		statusLabel = "failed"
		writeError(w, http.StatusBadRequest, code, "Provide a JSON Chat Completions request.")
		return
	}
	messages, opts, verr := parseChatRequest(input)
	if verr != nil {
		code = verr.code
		statusLabel = "failed"
		writeError(w, http.StatusBadRequest, verr.code, verr.message)
		return
	}
	reqType = classifyRequestType(input.Stream, opts)

	// Snapshot intended account ownership before entering the wait queue so an
	// account switch while queued cannot cross-bind this request to another account.
	var expectedBound *accountBinding
	if input.Model != core.Model && input.Model != core.SessionFixtureModel {
		var state core.AccountState
		var known bool
		expectedBound, accountID, state, known = s.inspectAccountModel(input.Model)
		if expectedBound == nil {
			if known {
				modelID = input.Model
			}
			statusLabel = "failed"
			code = s.writeAccountUnavailableError(w, input.Model, state, known)
			return
		}
	}

	modelID = input.Model
	var waitDur time.Duration
	lease, waitDur, err = s.scheduler.Acquire(r.Context(), reqID, accountID, input.Model)
	queueWaitMs = waitDur.Milliseconds()
	if err != nil {
		switch {
		case errors.Is(err, ErrQueueFull):
			code = "queue_full"
			statusLabel = "queue_full"
			writeError(w, http.StatusTooManyRequests, code, "Local request queue is full. Wait for the current request or retry later.")
		case errors.Is(err, ErrQueueTimeout):
			code = "queue_timeout"
			statusLabel = "queue_timeout"
			writeError(w, http.StatusGatewayTimeout, code, "The request timed out waiting in the local queue. Try again later.")
		case errors.Is(err, ErrQueueCancelled):
			code, statusLabel = "cancelled", "cancelled"
			if r.Context().Err() == nil {
				writeError(w, 499, code, "Queued requests were cancelled by the companion.")
			}
		case errors.Is(err, ErrAccountSwitched):
			code = "account_session_ended"
			statusLabel = "cancelled"
			writeError(w, http.StatusForbidden, code, "The companion active account switched or signed out; queued requests were cancelled.")
		case errors.Is(err, ErrServiceStopping):
			code = "service_not_running"
			statusLabel = "cancelled"
			writeError(w, http.StatusServiceUnavailable, code, "The local companion service is stopping.")
		default:
			code = "cancelled"
			statusLabel = "cancelled"
		}
		return
	}
	if r.Context().Err() != nil {
		return
	}

	var session context.Context
	isOnline := false
	requestPath := s.engine.Name()
	generate := func(ctx context.Context, msgs []core.Message, emit func(core.StreamChunk) error) (core.GenerateResult, error) {
		finish, genErr := s.engine.Generate(ctx, msgs, func(text string) error {
			return emit(core.StreamChunk{Text: text})
		})
		return core.GenerateResult{FinishReason: finish}, genErr
	}

	if input.Model == core.SessionFixtureModel {
		session = s.fixtureSessionContext()
		if session == nil {
			code = "fixture_session_required"
			statusLabel = "failed"
			writeError(w, http.StatusForbidden, code, "Start a valid local test session in the companion app.")
			return
		}
	} else if input.Model != core.Model {
		if !s.bindAccountForExecution(expectedBound, accountID) {
			code = "account_session_ended"
			statusLabel = "cancelled"
			writeError(w, http.StatusForbidden, code, "The companion active account switched or expired while queued; this request was not run.")
			return
		}
		bound = expectedBound
		boundAdded = true
		session = bound.ctx
		isOnline = bound.runtime.Online()
		if isOnline {
			requestPath = core.OnlineEngineName
		}
		generate = func(ctx context.Context, msgs []core.Message, emit func(core.StreamChunk) error) (core.GenerateResult, error) {
			return bound.runtime.Generate(ctx, input.Model, msgs, opts, emit)
		}
	}

	var ctx context.Context
	var cancel context.CancelFunc
	var timedOut atomic.Bool
	var idleTimer *time.Timer
	if isOnline {
		ctx, cancel = context.WithTimeout(lease.Ctx, onlineTotalTimeout)
		idleTimer = time.AfterFunc(onlineIdleTimeout, func() {
			timedOut.Store(true)
			cancel()
		})
		defer idleTimer.Stop()
	} else {
		ctx, cancel = context.WithTimeout(lease.Ctx, offlineTimeout)
	}
	defer cancel()

	if session != nil {
		if session.Err() != nil {
			cancel()
		}
		stopOnSessionEnd := context.AfterFunc(session, cancel)
		defer stopOnSessionEnd()
	}

	id := fmt.Sprintf("chatcmpl-%x", time.Now().UnixNano())
	created := time.Now().Unix()
	sw := newSSEStreamWriter(w, id, input.Model, opts.IncludeUsage, opts.LegacyFunctions)
	var combined strings.Builder
	var combinedReasoning strings.Builder
	var collectedTools []core.ToolCall
	writeFailed := false
	execStart := time.Now()
	s.diagMu.Lock()
	s.diag.Active = true
	s.diag.RequestPath = requestPath
	if s.diag.State == "running" {
		s.diag.Cleanup = "request_active"
	}
	s.diagMu.Unlock()

	res, err := generate(ctx, messages, func(chunk core.StreamChunk) error {
		if idleTimer != nil {
			idleTimer.Reset(onlineIdleTimeout)
		}
		if session != nil && session.Err() != nil {
			return session.Err()
		}
		if chunk.Text == "" && chunk.Reasoning == "" && chunk.ToolCall == nil {
			return nil
		}
		if firstByteMs < 0 {
			firstByteMs = time.Since(execStart).Milliseconds()
		}
		if !input.Stream {
			combined.WriteString(chunk.Text)
			combinedReasoning.WriteString(chunk.Reasoning)
			if chunk.ToolCall != nil {
				collectedTools = append(collectedTools, *chunk.ToolCall)
			}
			return nil
		}
		writeErr := sw.emitChunk(chunk)
		writeFailed = writeErr != nil
		return writeErr
	})

	usage = res.Usage
	finishReason = res.FinishReason
	if res.Retry != nil {
		rCopy := *res.Retry
		retryInfo = &rCopy
	} else if err != nil {
		cat, _ := core.ClassifyError(err)
		retryInfo = &core.RetryTelemetry{
			RawErrorCategory: string(cat),
			Retried:          false,
			Attempts:         1,
			RecoveryOutcome:  string(core.RetryOutcomeNonRetryable),
		}
	} else {
		retryInfo = &core.RetryTelemetry{
			RawErrorCategory: string(core.CategoryNone),
			Retried:          false,
			Attempts:         1,
			RecoveryOutcome:  string(core.RetryOutcomeNone),
		}
	}

	endedStatus := http.StatusForbidden
	endedMessage := ""
	if bound != nil && errors.Is(err, core.ErrAccountExpired) {
		s.expireAccount(bound)
		code = "account_auth_expired"
		statusLabel = "failed"
		if isOnline {
			endedStatus = http.StatusUnauthorized
			endedMessage = "Google account sign-in has expired. Re-import the Cookie or session file in the companion."
		} else {
			endedStatus = http.StatusForbidden
			endedMessage = "Mock authentication expired. Re-import the verification material in the companion."
		}
	} else if bound != nil && errors.Is(err, core.ErrAccountRestricted) {
		s.restrictAccount(bound)
		code = "account_restricted"
		statusLabel = "failed"
		endedStatus = http.StatusForbidden
		endedMessage = "The current Google account is restricted by AI Studio. Check the account status or switch accounts."
	} else if s.lifetime.Err() != nil || r.Context().Err() != nil {
		code = "cancelled"
		statusLabel = "cancelled"
	} else if bound != nil && session.Err() != nil {
		code = "account_session_ended"
		statusLabel = "cancelled"
		endedMessage = "The companion account signed out or changed. This generation has stopped."
	} else if session != nil && session.Err() != nil {
		code = "fixture_session_ended"
		statusLabel = "cancelled"
		endedMessage = "The local test session ended. Start it again in the companion app."
	}
	if r.Context().Err() != nil {
		return
	}
	if endedMessage != "" {
		if sw.started {
			_ = sendEvent(w, errorBody(code, endedMessage))
		} else {
			writeError(w, endedStatus, code, endedMessage)
		}
		return
	}
	if timedOut.Load() || errors.Is(ctx.Err(), context.DeadlineExceeded) {
		code = "request_timeout"
		statusLabel = "failed"
		if bound != nil && s.models != nil {
			s.models.RecordFailure(bound.accountID, input.Model, ModelStatusTemporarilyUnavailable, code, time.Now())
		}
		if sw.started {
			_ = sendEvent(w, errorBody(code, "The request timed out. Retry the request."))
		} else {
			writeError(w, http.StatusGatewayTimeout, code, "The request timed out. Retry the request.")
		}
		return
	}
	if ctx.Err() != nil {
		code, statusLabel = "cancelled", "cancelled"
		const message = "The request was cancelled by the companion."
		if sw.started {
			_ = sendEvent(w, errorBody(code, message))
		} else {
			writeError(w, 499, code, message)
		}
		return
	}
	if writeFailed {
		code = "client_write_failed"
		statusLabel = "failed"
		return
	}
	if err == nil && res.FinishReason == "" {
		switch res.ProviderFinishReason {
		case "malformed_function_call", "unexpected_tool_call", "malformed_response":
			err = &core.UpstreamError{Cause: core.ErrAbnormalFinish, Code: "upstream_abnormal_" + res.ProviderFinishReason}
		}
	}
	if err != nil || res.FinishReason == "" {
		statusLabel = "failed"
		status := http.StatusBadGateway
		msg := "The upstream generation failed. Retry the request."
		clientCode := "generation_failed"
		code = "generation_failed"
		var modelFailStatus ModelStatus
		switch {
		case errors.Is(err, core.ErrModelPermissionDenied):
			clientCode = "model_permission_denied"
			code = "model_permission_denied"
			detail := core.UpstreamDiagnosticCode(err)
			if detail != "" && detail != "model_permission_denied" {
				code = detail
			}
			status = http.StatusForbidden
			if detail == "model_permission_denied:budget_exceeded" {
				modelFailStatus = ModelStatusTemporarilyUnavailable
			} else {
				modelFailStatus = ModelStatusPermissionDenied
			}
			if custom := core.ProtocolErrorMessage(err); custom != "" {
				msg = custom
			} else {
				msg = "The current account has no access to the selected model (PERMISSION_DENIED); other available models are unaffected."
			}
		case errors.Is(err, core.ErrProxyConnect):
			clientCode = "proxy_connect_error"
			code = "proxy_connect_error"
			status = http.StatusBadGateway
			modelFailStatus = ModelStatusTemporarilyUnavailable
			if custom := core.ProtocolErrorMessage(err); custom != "" {
				msg = custom
			} else {
				msg = "Could not connect to Google AI Studio through the current proxy. Check the proxy settings."
			}
		case errors.Is(err, core.ErrQuota):
			clientCode = "quota"
			code = "quota"
			status = http.StatusTooManyRequests
			modelFailStatus = ModelStatusRateLimited
			if isOnline {
				msg = "Upstream quota reached or rate limited (429). Try again later."
			} else {
				msg = "The configured fixture returned a quota error."
			}
		case errors.Is(err, core.ErrContextOverflow):
			clientCode = "context_length_exceeded"
			code = "context_length_exceeded"
			status = http.StatusBadRequest
			msg = "Input context exceeds the selected model length limit. Shorten the history and retry."
		case errors.Is(err, core.ErrModelNotFound):
			clientCode = "model_not_found"
			code = "model_not_found"
			status = http.StatusNotFound
			modelFailStatus = ModelStatusRetired
			msg = "The selected model is not in the current account catalog. Refresh the model list in SillyTavern."
		case errors.Is(err, core.ErrStructuredOutputUnsupported):
			clientCode = "structured_output_unsupported"
			code = "structured_output_unsupported"
			status = http.StatusBadRequest
			if custom := core.ProtocolErrorMessage(err); custom != "" {
				msg = custom
			} else {
				msg = "The selected model does not support structured output (response_format)."
			}
		case errors.Is(err, core.ErrInvalidInput):
			clientCode = "invalid_input"
			code = "invalid_input"
			if detail := core.UpstreamDiagnosticCode(err); detail != "" {
				code = "invalid_input:" + detail
			}
			status = http.StatusBadRequest
			if custom := core.ProtocolErrorMessage(err); custom != "" {
				msg = custom
			} else {
				msg = "Request parameters, tool definitions or structured output Schema are invalid."
			}
		case errors.Is(err, core.ErrUnsupportedFeature):
			clientCode = "unsupported_feature"
			code = "unsupported_feature"
			if detail := core.UpstreamDiagnosticCode(err); detail != "" {
				code = "unsupported_feature:" + detail
			}
			status = http.StatusBadRequest
			if custom := core.ProtocolErrorMessage(err); custom != "" {
				msg = custom
			} else {
				msg = "The selected model or current version does not support an extended feature in the request."
			}
		case errors.Is(err, core.ErrContentBlocked):
			clientCode = "content_filter"
			code = "content_filter"
			if detail := core.UpstreamDiagnosticCode(err); detail != "" {
				code = "content_filter:" + detail
			}
			status = http.StatusBadRequest
			msg = "The upstream content safety policy blocked this request or its output."
		case errors.Is(err, core.ErrStreamInterrupted):
			clientCode = "upstream_stream_interrupted"
			code = "generation_failed:upstream_stream_interrupted"
			status = http.StatusBadGateway
			modelFailStatus = ModelStatusTemporarilyUnavailable
			msg = "The upstream response stream broke before completion. Please retry."
		case errors.Is(err, core.ErrAbnormalFinish):
			clientCode = "generation_failed"
			code = "generation_failed"
			if detail := core.UpstreamDiagnosticCode(err); detail != "" {
				clientCode = detail
				code = "generation_failed:" + detail
			}
			status = http.StatusBadGateway
			modelFailStatus = ModelStatusTemporarilyUnavailable
			msg = "The upstream model ended abnormally (e.g. tool call or response format error). Please retry."
		case errors.Is(err, core.ErrUpstreamRuntime):
			clientCode = "core_initialization_failed"
			code = "core_initialization_failed"
			if detail := core.UpstreamDiagnosticCode(err); detail != "" {
				code = "core_initialization_failed:" + detail
			}
			status = http.StatusBadGateway
			modelFailStatus = ModelStatusTemporarilyUnavailable
			msg = "Upstream runtime session state error. The companion will try to recover automatically; retry shortly."
		case errors.Is(err, core.ErrTransientServer):
			clientCode = "network_error"
			code = "network_error"
			if detail := core.UpstreamDiagnosticCode(err); detail != "" {
				code = "network_error:" + detail
			}
			status = http.StatusBadGateway
			modelFailStatus = ModelStatusTemporarilyUnavailable
			msg = "Google AI Studio upstream is temporarily unavailable (5xx). Try again later."
		case errors.Is(err, core.ErrNetwork):
			clientCode = "network_error"
			code = "network_error"
			status = http.StatusBadGateway
			modelFailStatus = ModelStatusTemporarilyUnavailable
			msg = "Network error connecting to Google AI Studio. Check network or proxy settings and retry."
		default:
			if detail := core.UpstreamDiagnosticCode(err); detail != "" {
				code = "generation_failed:" + detail
			}
			modelFailStatus = ModelStatusTemporarilyUnavailable
			if sw.started {
				msg = "The stream ended early due to an upstream error. Retry the request."
			}
		}
		if bound != nil && modelFailStatus != "" && s.models != nil {
			s.models.RecordFailure(bound.accountID, input.Model, modelFailStatus, clientCode, time.Now())
		}
		if sw.started {
			_ = sendEvent(w, errorBody(clientCode, msg))
		} else {
			writeError(w, status, clientCode, msg)
		}
		return
	}

	if bound != nil && s.models != nil {
		s.models.RecordSuccess(bound.accountID, input.Model, time.Now())
	}

	s.diagMu.Lock()
	if res.Usage != nil {
		s.diag.LastUsageSource = core.NormalizeUsageSource(res.Usage.Source)
	} else {
		s.diag.LastUsageSource = string(core.UsageSourceUnavailable)
	}
	if res.SchemaMode != core.SchemaModeNone {
		s.diag.LastSchemaMode = string(res.SchemaMode)
	}
	s.diagMu.Unlock()

	if input.Stream {
		if sw.finish(res) == nil {
			code = ""
			statusLabel = "completed"
		} else if ctx.Err() == nil {
			code = "client_write_failed"
			statusLabel = "failed"
		}
		return
	}

	resp := buildNonStreamResponse(
		id,
		created,
		input.Model,
		combined.String(),
		combinedReasoning.String(),
		collectedTools,
		opts.LegacyFunctions,
		res,
	)
	err = writeJSON(w, http.StatusOK, resp)
	if err == nil {
		code = ""
		statusLabel = "completed"
	} else if ctx.Err() == nil {
		code = "client_write_failed"
		statusLabel = "failed"
	}
}

func (s *Service) writeAccountUnavailableError(w http.ResponseWriter, model string, state core.AccountState, known bool) string {
	isFixtureModel := model == core.Model || model == core.SessionFixtureModel
	isGoogleModel := strings.HasPrefix(model, "gemini") || strings.HasPrefix(model, "gemma") ||
		strings.HasPrefix(model, "learnlm") || strings.HasPrefix(model, "imagen") ||
		strings.HasPrefix(model, "models/")
	switch {
	case state == core.AccountVerifying:
		writeError(w, http.StatusServiceUnavailable, "account_verifying", "Verifying the on-device account online and fetching the model list. Try again in a moment.")
		return "account_verifying"
	case state == core.AccountExpired && (known || !isFixtureModel):
		status := http.StatusUnauthorized
		msg := "Google account sign-in has expired. Re-import the Cookie or session file in the companion."
		if model == core.AccountModel {
			status = http.StatusForbidden
			msg = "Mock authentication expired. Re-import the verification material in the companion."
		}
		writeError(w, status, "account_auth_expired", msg)
		return "account_auth_expired"
	case state == core.AccountRestricted && (known || !isFixtureModel):
		writeError(w, http.StatusForbidden, "account_restricted", "The current Google account is restricted by AI Studio. Check the account status or switch accounts.")
		return "account_restricted"
	case state == core.AccountNetworkError && (known || !isFixtureModel):
		writeError(w, http.StatusBadGateway, "network_error", "The on-device account has not finished connecting online. Check network or proxy, then tap re-verify in the companion.")
		return "network_error"
	case state == core.AccountRateLimited && (known || !isFixtureModel):
		writeError(w, http.StatusTooManyRequests, "quota", "The current Google account hit the upstream rate limit (429). Try again later.")
		return "quota"
	case state == core.AccountRuntimeError && (known || !isFixtureModel):
		writeError(w, http.StatusBadGateway, "core_initialization_failed", "Companion core runtime error. Check diagnostics or restart the service.")
		return "core_initialization_failed"
	case state == core.AccountEmpty && isGoogleModel:
		writeError(w, http.StatusForbidden, "account_not_configured", "No active Google account configured. Import and enable an account in the companion first.")
		return "account_not_configured"
	case !known && (state == core.AccountOnlineReady || state == core.AccountMockReady):
		writeError(w, http.StatusNotFound, "model_not_found", "Requested model was not found in the active account catalog.")
		return "model_not_found"
	case !known:
		writeError(w, http.StatusBadRequest, "invalid_input", "Choose an available companion model.")
		return "invalid_input"
	default:
		writeError(w, http.StatusForbidden, "account_unavailable", "This model needs a valid verified account session in the companion.")
		return "account_unavailable"
	}
}

func sendEvent(w http.ResponseWriter, value any) error {
	frame, err := json.Marshal(value)
	if err != nil {
		return err
	}
	return flushFrame(w, frame)
}

func flushFrame(w http.ResponseWriter, frame []byte) error {
	if _, err := fmt.Fprintf(w, "data: %s\n\n", frame); err != nil {
		return err
	}
	if flusher, ok := w.(http.Flusher); ok {
		flusher.Flush()
	}
	return nil
}

func writeJSON(w http.ResponseWriter, status int, value any) error {
	body, err := json.Marshal(value)
	if err != nil {
		return err
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_, err = w.Write(body)
	return err
}

func errorBody(code, message string) map[string]any {
	return map[string]any{"error": map[string]string{"message": message, "type": code, "code": code}}
}

func writeError(w http.ResponseWriter, status int, code, message string) {
	_ = writeJSON(w, status, errorBody(code, message))
}
