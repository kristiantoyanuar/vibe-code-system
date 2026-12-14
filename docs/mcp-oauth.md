# OAuth for the MCP server

The Java MCP server is the OAuth resource server. An external authorization server handles sign-in, consent, client registration and token issuance. The admin app uses the platform's existing sign-in. MCP operators are approved by their OAuth subject IDs in each box's configuration. Every approved operator can use all MCP tools, including deploying code and changing the database.

## Set up the authorization server

WorkOS AuthKit is one option with documented support for MCP resource indicators and ChatGPT client metadata documents. Use a dedicated environment for these privileged tools.

1. Enable Connect for MCP. Add the exact public HTTPS endpoint, for example `https://box.example.com/mcp`, as a Resource Indicator. Require the client to request that resource.
2. Create the `mcp:operate` permission and add it under Connect → Configuration → MCP → Default scopes. Give the permission a consent description that explains it grants full MCP tool access. The box checks an operator allowlist as well as this scope, because WorkOS grants default scopes to dynamically registered clients without checking the user's permissions.
3. Record the issuer and JWKS endpoint published in the issuer's OAuth discovery document. Verify that the document advertises `S256` and the chosen client registration and token authentication methods. Use CIMD in the ChatGPT connection. If configuring callback or client allowlists, use the exact values shown in the connection's management page.
4. Record the provider's subject ID for each approved operator, such as `user_01...` in AuthKit. To remove access, remove the ID from the box configuration and restart the MCP server. Also revoke the user's authorization at the provider to invalidate refresh tokens.

[WorkOS MCP configuration](https://workos.com/docs/authkit/mcp) · [WorkOS default scopes and token claims](https://workos.com/docs/authkit/connect/token-claims) · [OpenAI authentication guide](https://developers.openai.com/plugins/build/auth)

Another issuer can be used if it provides the same OAuth discovery and RFC 8707 resource binding. The box expects an RS256 JWT access token with the configured issuer, the MCP URL in `aud`, an expiry, an approved `sub`, and `mcp:operate` in the space-delimited `scope` claim.

## Enable OAuth on the box

For Docker Compose, put these values in `.env` and recreate the box. For a native install, put them in the root-owned `/etc/super-engineer/mcp-oauth.env` before running the installer. Use simple shell-compatible assignments without spaces around `=`.

```dotenv
MCP_OAUTH_ISSUER=https://auth.example.com
MCP_OAUTH_RESOURCE=https://box.example.com/mcp
MCP_OAUTH_JWKS_URI=https://auth.example.com/oauth2/jwks
MCP_OAUTH_OPERATORS=user_01FIRST,user_01SECOND
```

OAuth replaces the install-password check on `/mcp` when enabled. Other routes retain their existing authentication. With all four settings empty, the box uses the existing MCP install-password configuration. Configure the public address and TLS using [the box's HTTPS setup](public-mcp.md).

## Verify the connection

1. Fetch `https://box.example.com/.well-known/oauth-protected-resource/mcp` and confirm its resource, authorization server and scope. A request to `/mcp` without credentials should get `401` with a Bearer challenge pointing to that metadata.
2. Add the HTTPS MCP URL to the ChatGPT connection and sign in as an approved operator. Use `server_health` to verify a tool call, then verify that a user outside the allowlist gets `403`.
3. If submitting a public plugin ZIP, include the authorization endpoints and client registration mode in the submission. [OpenAI submission requirements](https://developers.openai.com/plugins/deploy/submission#configure-authentication-for-submission)

If the box's existing `ADMIN` records must control OAuth access, an integration with the platform backend would be needed to map issuer and subject to the local user and check their current role. The existing admin session tokens are scoped to the box's application sign-in.
