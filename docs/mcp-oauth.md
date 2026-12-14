# OAuth for the MCP server

A box can host its own OAuth provider. The platform backend handles discovery, sign-in, consent and token issuance. The separate MCP server verifies tokens before running tools. Box OAuth grants full MCP access only to active `ADMIN` users who have changed their temporary password. The MCP server checks that the account still qualifies on each request.

## Install a box with OAuth

On a fresh interactive install with a public HTTPS address, choose `oauth` at **How should MCP clients sign in?** or press Enter to accept it. For `box.example.com`, the installer derives the issuer `https://box.example.com` and the resource `https://box.example.com/mcp`. It generates and retains a private signing key on the box. The install password remains required for the admin app.

A fresh private install defaults to `basic`. On an upgrade, **keep** preserves the existing mode. Select **oauth** to switch an existing box to the built-in provider, or **basic** to switch back. For an unattended public install or to update the issuer after changing a domain, set `MCP_AUTH=oauth` as well as `SITE_ADDRESS`. The installer saves the derived settings itself. An unattended install without `MCP_AUTH` keeps the existing configuration, or uses Basic Auth on a new box.

For Docker Compose, set `MCP_BOX_OAUTH_ISSUER=https://box.example.com` in `.env`, configure the same `SITE_ADDRESS` for Caddy and run the public profile. Compose retains the signing key in the `mcp-oauth` volume. Native signing keys are stored separately from the database export.

## Connect an OpenAI client

1. Add the public HTTPS `/mcp` URL in ChatGPT or Codex. Use Client ID Metadata Documents (CIMD) if the client prompts for the registration mode.
2. When the box opens in your browser, sign in with an existing box `ADMIN` account and approve the `mcp:operate` scope. It allows all MCP tools, including deploying code and changing the database.
3. Verify access with `server_health`. A locked, disabled or demoted administrator loses access on subsequent MCP requests.

The box supports the stable ChatGPT client metadata document and Codex's published native client document. It checks redirect URIs, requires authorization code with S256 PKCE, and binds the token to the exact MCP URL. The clients use public token exchange with no shared client secret. Access tokens expire after 15 minutes and the client must authorize again after expiry.

For diagnostics, fetch `/.well-known/oauth-authorization-server` and `/.well-known/oauth-protected-resource/mcp` on the box's HTTPS address. An unauthenticated request to `/mcp` should return a `401` with a Bearer challenge. For a public plugin submission, include the OAuth endpoints and registration mode in the submission. [OpenAI authentication guide](https://developers.openai.com/plugins/build/auth) · [Submission requirements](https://developers.openai.com/plugins/deploy/submission#configure-authentication-for-submission)

## Keep an existing external issuer

An installation already configured with an external issuer can keep it on upgrade. Docker Compose still accepts the following values for an issuer that supports OAuth discovery, RFC 8707 resource binding, and RS256 JWT access tokens. Configure either the box issuer or the external issuer.

```dotenv
MCP_OAUTH_ISSUER=https://auth.example.com
MCP_OAUTH_RESOURCE=https://box.example.com/mcp
MCP_OAUTH_JWKS_URI=https://auth.example.com/oauth2/jwks
MCP_OAUTH_OPERATORS=user_01FIRST,user_01SECOND
```

The external issuer mode uses its own subject allowlist to approve operators. [WorkOS AuthKit example](https://workos.com/docs/authkit/mcp)
