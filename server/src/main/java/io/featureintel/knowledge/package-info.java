/**
 * Knowledge and owner lookup: answers "who owns", "who changed" and "what depends on" a feature, module, file or
 * class name from data the project already holds (feature owners, ownership scores with their evidence, CODEOWNERS,
 * git history at the reference branch, the dependency graph). Rule-based and local: no language model and no
 * external service, and every answer lists the evidence it rests on.
 */
package io.featureintel.knowledge;
