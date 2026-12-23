//! The box's MCP server. It owns no data: every tool calls the main application.
//!
//! Tool names, descriptions and input schemas are the ones recorded from the Java server
//! (`reference/tools.json`). `tools.rs` says what each one asks the main application.

mod access;
mod api;
mod args;
mod health;
mod screens;
mod tools;

use rmcp::transport::streamable_http_server::{
    StreamableHttpServerConfig, StreamableHttpService, session::never::NeverSessionManager,
};
use std::sync::Arc;

#[tokio::main(flavor = "current_thread")]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let port: u16 = std::env::var("MCP_PORT").ok().map(|p| p.parse()).transpose()?.unwrap_or(8081);
    // HTTPS is only used for an external issuer's keys; clients need a provider when built.
    // ring builds without a C toolchain setup for the Alpine binary; rustls marks it as lacking post-quantum.
    #[allow(deprecated)]
    let _ = rustls::crypto::ring::default_provider().install_default();
    let server = tools::Server::new()?;
    let access = Arc::new(access::Access::from_env()?);

    // No sessions: the server never sends anything on its own, so nothing has to be kept between
    // requests, and a restart does not disconnect clients.
    let mut config = StreamableHttpServerConfig::default();
    config.legacy_session_mode = false;
    config.json_response = true;
    let mcp = StreamableHttpService::new(
        move || Ok(server.clone()),
        Arc::new(NeverSessionManager::default()),
        config,
    );

    // Only nginx, on the same machine, talks to this server.
    let listener = tokio::net::TcpListener::bind(("127.0.0.1", port)).await?;
    let app = axum::Router::new().route_service("/mcp", mcp);
    axum::serve(listener, access::routes(access, app)).await?;
    Ok(())
}
