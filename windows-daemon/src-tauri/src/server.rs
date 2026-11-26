use std::net::SocketAddr;

use axum::{
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        State,
    },
    http::StatusCode,
    response::IntoResponse,
    routing::{get, post},
    Json, Router,
};
use futures_util::StreamExt;
use serde_json::json;
use tokio::sync::mpsc;

use crate::protocol::{
    ExtensionState, GameModePayload, GameModeResponse, HandoffPayload, HandoffResponse,
    HealthResponse, StatusResponse, LOCAL_BRIDGE_HOST, LOCAL_BRIDGE_STATE_PATH,
    LOCAL_BRIDGE_WS_PATH, PORT_DEVICE_HTTP_WS, PORT_LOCAL_EXTENSION_BRIDGE,
};
use crate::state::{forward_ws_outbound, AppState};

pub fn spawn_servers(state: AppState) {
    spawn_lan_server(state.clone());
    spawn_extension_bridge_server(state);
}

fn spawn_lan_server(state: AppState) {
    tokio::spawn(async move {
        let app = Router::new()
            .route("/health", get(handle_health))
            .route("/status", get(handle_status))
            .route("/handoff", post(handle_handoff))
            .route("/game-mode", post(handle_game_mode))
            .with_state(state);

        let addr = SocketAddr::from(([0, 0, 0, 0], PORT_DEVICE_HTTP_WS));
        tracing::info!("Starting LAN HTTP server on {}", addr);

        match tokio::net::TcpListener::bind(addr).await {
            Ok(listener) => {
                if let Err(e) = axum::serve(listener, app).await {
                    tracing::error!("LAN HTTP server error: {}", e);
                }
            }
            Err(e) => {
                tracing::error!("Failed to bind LAN HTTP server on {}: {}", addr, e);
            }
        }
    });
}

fn spawn_extension_bridge_server(state: AppState) {
    tokio::spawn(async move {
        let app = Router::new()
            .route(LOCAL_BRIDGE_WS_PATH, get(handle_ws_upgrade))
            .route(LOCAL_BRIDGE_STATE_PATH, post(handle_extension_state))
            .with_state(state);

        let addr: SocketAddr = format!("{}:{}", LOCAL_BRIDGE_HOST, PORT_LOCAL_EXTENSION_BRIDGE)
            .parse()
            .expect("Valid local bridge SocketAddr");
        tracing::info!("Starting Local Extension Bridge on {}", addr);

        match tokio::net::TcpListener::bind(addr).await {
            Ok(listener) => {
                if let Err(e) = axum::serve(listener, app).await {
                    tracing::error!("Extension bridge server error: {}", e);
                }
            }
            Err(e) => {
                tracing::error!("Failed to bind Extension bridge on {}: {}", addr, e);
            }
        }
    });
}

async fn handle_health(State(state): State<AppState>) -> Json<HealthResponse> {
    Json(HealthResponse {
        status: "ok".to_string(),
        app: "anywatch".to_string(),
        device_id: state.device_id.clone(),
    })
}

async fn handle_status(State(state): State<AppState>) -> Json<StatusResponse> {
    let active_app = state.active_app.read().await.clone();
    Json(StatusResponse {
        is_locked: false,
        active_app,
    })
}

async fn handle_handoff(
    State(state): State<AppState>,
    Json(payload): Json<HandoffPayload>,
) -> (StatusCode, Json<HandoffResponse>) {
    let status = state.handle_incoming_handoff(payload).await;
    (StatusCode::OK, Json(HandoffResponse { status }))
}

async fn handle_game_mode(
    State(state): State<AppState>,
    Json(payload): Json<GameModePayload>,
) -> (StatusCode, Json<GameModeResponse>) {
    let status = state.handle_incoming_game_mode(payload).await;
    (StatusCode::OK, Json(GameModeResponse { status }))
}

async fn handle_extension_state(
    State(state): State<AppState>,
    Json(ext_state): Json<ExtensionState>,
) -> impl IntoResponse {
    tracing::debug!(url = %ext_state.url, timestamp_ms = ext_state.timestamp_ms, "POST /extension/state");
    state.extension_bridge.update_state(ext_state).await;
    (StatusCode::OK, Json(json!({ "status": "ok" })))
}

async fn handle_ws_upgrade(
    ws: WebSocketUpgrade,
    State(state): State<AppState>,
) -> impl IntoResponse {
    ws.on_upgrade(move |socket| handle_ws_connection(socket, state))
}

async fn handle_ws_connection(socket: WebSocket, state: AppState) {
    tracing::info!("Browser Extension connected via WebSocket");
    let (sink, mut stream) = socket.split();
    let (tx, rx) = mpsc::unbounded_channel::<String>();

    state.extension_bridge.set_ws_sender(Some(tx)).await;

    let send_task = tokio::spawn(forward_ws_outbound(rx, sink));

    while let Some(msg_res) = stream.next().await {
        match msg_res {
            Ok(Message::Text(text)) => {
                match serde_json::from_str::<ExtensionState>(&text) {
                    Ok(ext_state) => {
                        tracing::debug!(
                            url = %ext_state.url,
                            timestamp_ms = ext_state.timestamp_ms,
                            "Received ExtensionState via WebSocket"
                        );
                        state.extension_bridge.update_state(ext_state).await;
                    }
                    Err(e) => {
                        tracing::debug!("Ignoring non-state WS message '{}': {}", text, e);
                    }
                }
            }
            Ok(Message::Close(_)) => {
                tracing::info!("Browser Extension WebSocket closed");
                break;
            }
            Ok(Message::Ping(_)) | Ok(Message::Pong(_)) | Ok(Message::Binary(_)) => {}
            Err(e) => {
                tracing::warn!("Browser Extension WebSocket error: {}", e);
                break;
            }
        }
    }

    state.extension_bridge.set_ws_sender(None).await;
    send_task.abort();
}
