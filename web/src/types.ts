// Mirrors the server's JSON shapes (see server/src/main/java/io/featureintel).

export type Source =
  | 'MANUAL'
  | 'GIT'
  | 'BRANCH_NAME'
  | 'COMMIT_HISTORY'
  | 'CODEOWNERS'
  | 'REVIEW_TRAILER'
  | 'DEMO_SEED';
export type Confirmation = 'INFERRED' | 'CONFIRMED' | 'REJECTED';
export type FeatureStatus = 'DRAFT' | 'ACTIVE' | 'DONE' | 'ARCHIVED';
export type BranchKind = 'MAIN' | 'INTEGRATION' | 'FEATURE' | 'RELEASE' | 'OTHER';

export interface Project {
  id: number;
  key: string;
  name: string;
  description: string | null;
}

export interface PersonRef {
  id: number;
  name: string;
  email: string;
}

export interface OwnerRef {
  person: PersonRef;
  source: Source;
  confirmation: Confirmation;
}

export interface BranchRef {
  repository: string;
  name: string;
  kind: BranchKind;
  exclusiveCommits: number;
  deleted: boolean;
}

export interface FeatureCard {
  key: string;
  name: string;
  description: string | null;
  status: FeatureStatus;
  confirmation: Confirmation;
  owner: OwnerRef | null;
  branches: BranchRef[];
  modules: string[];
  dependsOn: string[];
  dependedBy: string[];
}

export interface OwnershipRef {
  ownershipId: number;
  person: PersonRef;
  score: number;
  source: Source;
  confirmation: Confirmation;
  evidence: Record<string, unknown>;
}

export interface ModuleCard {
  id: number;
  repository: string;
  path: string;
  name: string;
  maintainer: OwnershipRef | null;
  codeowners: OwnershipRef[];
  recentModifier: OwnershipRef | null;
  reviewer: OwnershipRef | null;
  contributors: OwnershipRef[];
  rejected: OwnershipRef[];
  features: string[];
}

export interface FeatureMap {
  project: { key: string; name: string; description: string | null };
  stats: {
    repositories: number;
    activeBranches: number;
    features: number;
    draftFeatures: number;
    modules: number;
    people: number;
    unconfirmedOwners: number;
  };
  domains: { id: number | null; name: string; features: FeatureCard[] }[];
  modules: ModuleCard[];
  people: PersonRef[];
}

export interface Feature {
  id: number;
  key: string;
  name: string;
  description: string | null;
  domainId: number | null;
  domainName: string | null;
  status: FeatureStatus;
  ownerPersonId: number | null;
  ownerSource: Source | null;
  ownerConfirmation: Confirmation | null;
  requirementVersion: string | null;
  designVersion: string | null;
  source: Source;
  confirmation: Confirmation;
  updatedAt: string;
  version: number;
}

export interface BranchLink {
  id: number;
  repositoryName: string;
  branchName: string;
  kind: BranchKind;
  deleted: boolean;
  exclusiveCommits: number;
  lastCommitAt: string | null;
  source: Source;
  confirmation: Confirmation;
}

export interface ModuleLink {
  id: number;
  moduleId: number;
  repositoryName: string;
  path: string;
  name: string;
  source: Source;
  confirmation: Confirmation;
  evidence: Record<string, unknown>;
}

export interface DependencyLink {
  id: number;
  featureKey: string;
  featureName: string;
  description: string | null;
  source: Source;
  confirmation: Confirmation;
}

export interface FeatureDetail {
  feature: Feature;
  branches: BranchLink[];
  modules: ModuleLink[];
  dependsOn: DependencyLink[];
  dependedBy: DependencyLink[];
  baselines: { id: number; capturedAt: string; note: string | null }[];
}

export interface CodeRepository {
  id: number;
  name: string;
  integrationBranches: string[];
  lastScannedAt: string | null;
}

export interface AiSession {
  id: number;
  tool: string;
  repository: string | null;
  branch: string | null;
  stage: 'PERSONAL' | 'SHARED' | string;
  featureKey: string | null;
  featureName: string | null;
  personId: number | null;
  personName: string | null;
  model: string | null;
  startedAt: string;
  lastEventAt: string;
  endedAt: string | null;
  endReason: string | null;
  fileEdits: number;
  files: string[];
  modules: string[];
}
