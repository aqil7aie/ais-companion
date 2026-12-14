package localapi

import (
	"net/http"
	"strings"
)

// ErrorExplanation provides a machine-readable code together with a truthful
// Chinese explanation and actionable suggestion for UI and diagnostics.
type ErrorExplanation struct {
	Code       string `json:"code"`
	HTTPStatus int    `json:"http_status"`
	Category   string `json:"category"`
	Title      string `json:"title"`
	Message    string `json:"message"`
	Suggestion string `json:"suggestion"`
}

var errorCatalog = []ErrorExplanation{
	{
		Code:       "service_not_running",
		HTTPStatus: http.StatusServiceUnavailable,
		Category:   "service",
		Title:      "Local service not started",
		Message:    "The AIS Companion service has not started or has stopped.",
		Suggestion: "Tap “Start service” in the companion; send requests from SillyTavern once the status shows running.",
	},
	{
		Code:       "port_unavailable",
		HTTPStatus: http.StatusServiceUnavailable,
		Category:   "service",
		Title:      "Local listen port in use",
		Message:    "The configured 127.0.0.1 local listen port is already used by another process.",
		Suggestion: "Close the app occupying the port, or pick another free local port in the companion settings and restart the service.",
	},
	{
		Code:       "unauthorized",
		HTTPStatus: http.StatusUnauthorized,
		Category:   "auth",
		Title:      "Pairing authentication failed",
		Message:    "The request is missing a valid Bearer pairing key, or carries an illegal cross-origin header.",
		Suggestion: "Copy the current pairing key from the companion and paste it into the Custom OpenAI API Key field in SillyTavern.",
	},
	{
		Code:       "account_not_configured",
		HTTPStatus: http.StatusForbidden,
		Category:   "account",
		Title:      "No active account configured",
		Message:    "No enabled online account; online models cannot be called.",
		Suggestion: "Import a Google AI Studio Cookie or session file in the companion and set it as the active account.",
	},
	{
		Code:       "account_auth_expired",
		HTTPStatus: http.StatusUnauthorized,
		Category:   "account",
		Title:      "Account session expired",
		Message:    "The current Google account session has expired or was revoked upstream.",
		Suggestion: "Sign in to Google AI Studio again in the browser, export the latest Cookie/session file and update this account credentials.",
	},
	{
		Code:       "account_restricted",
		HTTPStatus: http.StatusForbidden,
		Category:   "account",
		Title:      "Account access restricted",
		Message:    "Google AI Studio denied access for the current account.",
		Suggestion: "Check this Google account status, region or terms consent on the AI Studio website, or switch accounts.",
	},
	{
		Code:       "model_permission_denied",
		HTTPStatus: http.StatusForbidden,
		Category:   "model",
		Title:      "Insufficient model permission",
		Message:    "The current account has no access to the selected model (upstream returned PERMISSION_DENIED); other models on the account are unaffected.",
		Suggestion: "Refresh the model list and pick another model this account can access.",
	},
	{
		Code:       "model_not_found",
		HTTPStatus: http.StatusNotFound,
		Category:   "model",
		Title:      "Model not found",
		Message:    "The requested model is not in the active account model catalog.",
		Suggestion: "Refresh the active account model catalog in the companion, then re-fetch and select an available model in SillyTavern.",
	},
	{
		Code:       "unsupported_feature",
		HTTPStatus: http.StatusBadRequest,
		Category:   "model",
		Title:      "Model or protocol capability not supported",
		Message:    "The selected model does not support an extended capability used in the request (e.g. tool calls), or the request contains a feature this version does not support (e.g. multimodal).",
		Suggestion: "Switch to a model supporting the capability, or turn off unsupported items in the current preset and retry.",
	},
	{
		Code:       "quota",
		HTTPStatus: http.StatusTooManyRequests,
		Category:   "upstream",
		Title:      "Upstream rate limit or insufficient quota",
		Message:    "Upstream Google AI Studio returned rate limit or quota exceeded (429).",
		Suggestion: "Wait a moment and retry, or lower the request rate; the companion will not rotate accounts to bypass upstream limits.",
	},
	{
		Code:       "queue_full",
		HTTPStatus: http.StatusTooManyRequests,
		Category:   "scheduler",
		Title:      "Local request queue full",
		Message:    "A request is already running and the waiting queue is full.",
		Suggestion: "Wait for existing requests to finish, cancel extra requests, or increase the max waiting queue capacity in settings.",
	},
	{
		Code:       "queue_timeout",
		HTTPStatus: http.StatusGatewayTimeout,
		Category:   "scheduler",
		Title:      "Request queue timeout",
		Message:    "The request waited in the local queue longer than the configured queue timeout without running.",
		Suggestion: "Wait for the previous long generation to finish and retry, or increase the queue timeout in settings.",
	},
	{
		Code:       "network_error",
		HTTPStatus: http.StatusBadGateway,
		Category:   "network",
		Title:      "Network connection failed",
		Message:    "Could not connect properly to the Google AI Studio upstream service.",
		Suggestion: "Check on-device network connectivity, VPN or system proxy settings and retry.",
	},
	{
		Code:       "proxy_config_error",
		HTTPStatus: http.StatusBadRequest,
		Category:   "network",
		Title:      "Proxy configuration error",
		Message:    "Proxy protocol, host address, port or auth settings are malformed.",
		Suggestion: "Check the proxy mode (follow system/direct/HTTP/HTTPS/SOCKS5) and host port (1-65535), then test the connection again.",
	},
	{
		Code:       "proxy_connect_error",
		HTTPStatus: http.StatusBadGateway,
		Category:   "network",
		Title:      "Proxy connection failed",
		Message:    "Could not connect to the configured proxy server, or proxy handshake/auth failed.",
		Suggestion: "Make sure the local or remote proxy service is running, the protocol type matches, and the username/password are correct.",
	},
	{
		Code:       "request_timeout",
		HTTPStatus: http.StatusGatewayTimeout,
		Category:   "upstream",
		Title:      "Upstream generation timed out",
		Message:    "The upstream response produced no new output for too long, or total time exceeded the limit.",
		Suggestion: "Shorten the input context or reduce the output length and retry.",
	},
	{
		Code:       "upstream_stream_interrupted",
		HTTPStatus: http.StatusBadGateway,
		Category:   "upstream",
		Title:      "Stream connection interrupted",
		Message:    "The upstream response stream disconnected before the completion marker.",
		Suggestion: "Usually a network fluctuation or temporary upstream interruption; send the request again.",
	},
	{
		Code:       "content_filter",
		HTTPStatus: http.StatusBadRequest,
		Category:   "upstream",
		Title:      "Stopped by content policy",
		Message:    "The upstream content safety policy blocked this input or output.",
		Suggestion: "Adjust the prompt or conversation context and retry.",
	},
	{
		Code:       "tool_call_error",
		HTTPStatus: http.StatusBadGateway,
		Category:   "protocol",
		Title:      "Tool call error",
		Message:    "Tool call argument validation failed, or upstream returned a malformed tool call result.",
		Suggestion: "Check that the SillyTavern tool definition Schema is valid, or retry this generation.",
	},
	{
		Code:       "structured_output_unsupported",
		HTTPStatus: http.StatusBadRequest,
		Category:   "protocol",
		Title:      "Structured output not supported",
		Message:    "The selected model or current channel does not support the requested JSON Schema structured output configuration.",
		Suggestion: "Switch to a model supporting structured output, or simplify the Schema keywords and retry.",
	},
	{
		Code:       "core_initialization_failed",
		HTTPStatus: http.StatusInternalServerError,
		Category:   "runtime",
		Title:      "Core runtime error",
		Message:    "Companion core engine or built-in SpiderMonkey runtime failed to initialize.",
		Suggestion: "Export a redacted diagnostic report to check architecture/runtime environment, and try restarting the companion.",
	},
	{
		Code:       "cancelled",
		HTTPStatus: 499,
		Category:   "client",
		Title:      "Cancelled by user",
		Message:    "The request was cancelled by the client or user while queued or generating.",
		Suggestion: "To continue, simply send the request again.",
	},
	{
		Code:       "reauth_required",
		HTTPStatus: http.StatusUnauthorized,
		Category:   "account",
		Title:      "Account re-authentication required",
		Message:    "The active account session expired or access is restricted; the service stopped auto-retrying and waits for you.",
		Suggestion: "Re-import the latest Google AI Studio Cookie in the companion, or switch to another available account.",
	},
	{
		Code:       "network_recovering",
		HTTPStatus: http.StatusServiceUnavailable,
		Category:   "network",
		Title:      "Network recovering",
		Message:    "Network environment, VPN or proxy change detected; the companion is reconnecting.",
		Suggestion: "Wait a moment for recovery to finish, then send a new request; no need to restart the companion manually.",
	},
	{
		Code:       "runtime_recovering",
		HTTPStatus: http.StatusServiceUnavailable,
		Category:   "runtime",
		Title:      "Core runtime recovering",
		Message:    "The companion is reinitializing the core runtime or syncing the model catalog.",
		Suggestion: "Wait a few seconds until the status returns to running.",
	},
	{
		Code:       "update_check_failed",
		HTTPStatus: http.StatusBadGateway,
		Category:   "update",
		Title:      "Update check failed",
		Message:    "Could not fetch the latest version info from the release source.",
		Suggestion: "Check network or proxy settings, then check for updates manually again.",
	},
	{
		Code:       "update_download_failed",
		HTTPStatus: http.StatusBadGateway,
		Category:   "update",
		Title:      "Update download failed",
		Message:    "Network interruption or write failure while downloading the update package.",
		Suggestion: "You can download again; the installed version is unaffected.",
	},
	{
		Code:       "update_verify_failed",
		HTTPStatus: http.StatusBadRequest,
		Category:   "update",
		Title:      "Update package verification failed",
		Message:    "Downloaded file failed SHA-256 hash or package integrity verification.",
		Suggestion: "Rejected and cleaned up the corrupt file; download the official release package again.",
	},
	{
		Code:       "update_signature_invalid",
		HTTPStatus: http.StatusForbidden,
		Category:   "update",
		Title:      "Update signature verification failed",
		Message:    "Update package signature does not match the trusted publisher certificate fingerprint, or the signature is corrupt.",
		Suggestion: "Upgrade stopped for security. Only use signed packages from the official trusted release channel.",
	},
	{
		Code:       "update_busy_generating",
		HTTPStatus: http.StatusConflict,
		Category:   "update",
		Title:      "Upgrade postponed while generating",
		Message:    "A model generation request is running; auto-restart update is postponed to avoid interrupting it.",
		Suggestion: "Wait for the current conversation to finish before installing the upgrade.",
	},
	{
		Code:       "fatal_error",
		HTTPStatus: http.StatusInternalServerError,
		Category:   "runtime",
		Title:      "Unrecoverable fault",
		Message:    "The companion hit a serious error it cannot recover from automatically and stopped the auto-restart loop.",
		Suggestion: "Export a redacted diagnostic report to find the cause, fix it manually and restart.",
	},
}

var errorCatalogByCode = func() map[string]ErrorExplanation {
	m := make(map[string]ErrorExplanation, len(errorCatalog))
	for _, item := range errorCatalog {
		m[item.Code] = item
	}
	return m
}()

// AllErrorCatalog returns a copy of the unified Chinese error explanation table.
func AllErrorCatalog() []ErrorExplanation {
	return append([]ErrorExplanation(nil), errorCatalog...)
}

// ExplainError looks up a machine-readable error code (including prefixed detail
// codes like "content_filter:upstream_blocked_safety") and returns its explanation.
func ExplainError(code string) ErrorExplanation {
	normalized := strings.TrimSpace(code)
	if normalized == "" {
		return ErrorExplanation{
			Code:       "ok",
			HTTPStatus: http.StatusOK,
			Category:   "ok",
			Title:      "OK",
			Message:    "No error.",
			Suggestion: "",
		}
	}
	if item, ok := errorCatalogByCode[normalized]; ok {
		return item
	}
	// Strip detail suffix (e.g. "unsupported_feature:model_tools_unsupported").
	base, detail, hasDetail := strings.Cut(normalized, ":")
	if hasDetail {
		if item, ok := errorCatalogByCode[detail]; ok {
			item.Code = normalized
			return item
		}
		if detail == "upstream_abnormal_malformed_function_call" || detail == "upstream_abnormal_unexpected_tool_call" {
			item := errorCatalogByCode["tool_call_error"]
			item.Code = normalized
			return item
		}
		if item, ok := errorCatalogByCode[base]; ok {
			item.Code = normalized
			return item
		}
	}
	switch base {
	case "body_too_large":
		return ErrorExplanation{Code: normalized, HTTPStatus: http.StatusRequestEntityTooLarge, Category: "request", Title: "Request body too large", Message: "Shorten the message or remove large attachments and retry."}
	case "not_found":
		return ErrorExplanation{Code: normalized, HTTPStatus: http.StatusNotFound, Category: "request", Title: "Endpoint or method not found", Message: "The requested endpoint route or control method does not exist.", Suggestion: "Check the client version or request path."}
	case "host_forbidden":
		return ErrorExplanation{Code: normalized, HTTPStatus: http.StatusForbidden, Category: "auth", Title: "Host header rejected", Message: "Only the companion current loopback address (127.0.0.1:port) may access the local service.", Suggestion: "Use the local endpoint address shown in the companion app."}
	case "account_verifying":
		return ErrorExplanation{Code: normalized, HTTPStatus: http.StatusServiceUnavailable, Category: "account", Title: "Verifying account", Message: "Verifying the on-device account online and refreshing the model catalog. Try again in a moment.", Suggestion: "Retry the request after verification completes."}
	case "fixture_session_required", "fixture_session_ended":
		return ErrorExplanation{Code: normalized, HTTPStatus: http.StatusForbidden, Category: "account", Title: "Offline test session not ready", Message: "Offline test session not started or already ended.", Suggestion: "Restart the offline test session in the companion."}
	case "client_write_failed":
		return ErrorExplanation{Code: normalized, HTTPStatus: 499, Category: "request", Title: "Client write interrupted", Message: "The connection dropped while writing the response back to the local client.", Suggestion: "If you did not cancel, check the host client connection and retry."}
	case "invalid_input", "invalid_json", "invalid_settings", "context_length_exceeded", "unsupported_content_type", "unsupported_tool_type", "unsupported_tool_choice":
		title := "Invalid request parameters"
		message := "Check the model, messages and generation parameters and retry."
		if base == "context_length_exceeded" {
			title, message = "Context too long", "Shorten the context and retry."
		} else if base == "invalid_settings" {
			title, message = "Invalid startup configuration", "Companion worker startup configuration is malformed."
		}
		return ErrorExplanation{Code: normalized, HTTPStatus: http.StatusBadRequest, Category: "request", Title: title, Message: message}
	}
	// Map aliases to canonical explanations without masking real code.
	alias := ""
	switch normalized {
	case "busy":
		alias = "queue_full"
	case "upstream_rate_limited":
		alias = "quota"
	case "account_unavailable", "account_session_ended":
		alias = "account_not_configured"
	case "model_tools_unsupported":
		alias = "unsupported_feature"
	case "runtime_error", "worker_start_failed", "worker_exited", "native_load_failed":
		alias = "core_initialization_failed"
	case "upstream_abnormal_malformed_function_call", "upstream_abnormal_unexpected_tool_call", "upstream_abnormal_malformed_response", "generation_failed:upstream_abnormal_malformed_response":
		alias = "tool_call_error"
	}
	if alias != "" {
		if item, ok := errorCatalogByCode[alias]; ok {
			item.Code = normalized
			return item
		}
	}
	return ErrorExplanation{
		Code:       normalized,
		HTTPStatus: http.StatusBadGateway,
		Category:   "upstream",
		Title:      "Request processing failed",
		Message:    "An upstream or internal error occurred (" + normalized + "）。",
		Suggestion: "Retry the request; if it persists, export a redacted diagnostic report to investigate.",
	}
}
