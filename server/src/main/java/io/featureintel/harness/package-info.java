/**
 * AI harness integration: receives hook events from Claude Code, Codex and other coding agents (via the local
 * {@code fi-hook.py} adapter), injects the current feature's context at session start, and records which files and
 * modules each session touched. Prompts, replies and transcripts are never stored.
 */
package io.featureintel.harness;
