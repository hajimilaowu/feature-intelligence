/**
 * Authentication. People sign in with OpenID Connect (any standard provider) when an issuer is configured;
 * machine callers (AI tool hooks, git/CI webhooks) present an API token, and GitHub webhooks may instead be
 * verified by their HMAC signature.
 */
package io.featureintel.security;
