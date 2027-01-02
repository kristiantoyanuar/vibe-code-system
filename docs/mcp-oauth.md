# OAuth for the MCP server

A box can host its own OAuth provider. The platform backend handles discovery, sign-in, consent and token issuance. The separate MCP server verifies tokens before running tools. Who may sign in, with which applications and whether they get full or read-only access is set in the admin app (`mcp-access-design.md`). By default active `ADMIN` users who have changed their temporary password have full access and nobody else has any. The MCP server checks on each request. The Java MCP server knows no read-only level and accepts full access only.

## Install a box with OAuth

On a fresh interactive install with a public HTTPS address, choose `oauth` at **How should MCP clients sign in?** or press Enter to accept it. For `box.example.com`, the installer derives the issuer `https://box.example.com` and the resource `https://box.example.com/mcp`. It generates and retains a private signing key on the box. The install password remains required for the admin app.

A fresh private install defaults to `basic`, which means access tokens only. On an upgrade, **keep** preserves the existing mode. Select **oauth** to switch an existing box to the built-in provider, or **basic** to switch back. For an unattended public install or to update the issuer after changing a domain, set `MCP_AUTH=oauth` as well as `SITE_ADDRESS`. The installer saves the derived settings itself. An unattended install without `MCP_AUTH` keeps the existing configuration, or uses tokens only on a new box.

For Docker Compose, set `MCP_BOX_OAUTH_ISSUER=https://box.example.com` in `.env`, configure the same `SITE_ADDRESS` for Caddy and run the public profile. Compose retains the signing key in the `mcp-oauth` volume. Native signing keys are stored separately from the database export.

## Connect Claude

Switch **Claude Code** or **Claude** on in the box's MCP access settings; both start off. Then add the public HTTPS `/mcp` URL (for Claude Code: `claude mcp add --transport http box https://box.example.com/mcp`, then `/mcp` to sign in). Not yet tried with the real clients.

## Connect an OpenAI client

1. Add the public HTTPS `/mcp` URL in ChatGPT or Codex. Use Client ID Metadata Documents (CIMD) if the client prompts for the registration mode.
2. When the box opens in your browser, sign in with a box account that has MCP access and approve the `mcp:operate` scope. With full access it allows all MCP tools, including deploying code and changing the database; a read-only user gets the reading tools only.
3. Verify access with `server_health`. A locked, disabled or demoted administrator loses access on subsequent MCP requests.

The box knows the client metadata documents of ChatGPT, Codex, Claude Code and Claude. It checks redirect URIs, requires authorization code with S256 PKCE, and binds the token to the exact MCP URL. The clients use public token exchange with no shared client secret. Access tokens expire after 30 days and the client must authorize again after expiry.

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
