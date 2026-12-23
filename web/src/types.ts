// Mirrors the server's JSON shapes (see server/src/main/java/io/featureintel).

export type Source =
  | 'MANUAL'
  | 'GIT'
  | 'BRANCH_NAME'
  | 'COMMIT_HISTORY'
  | 'COMMIT_MESSAGE'
  | 'CODEOWNERS'
  | 'REVIEW_TRAILER'
  | 'DEMO_SEED'
  | 'HARNESS';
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
  /** Set when the feature has no domain and was placed here because it shares modules or dependencies with it. */
  domainHint?: string | null;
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
  location: string;
  integrationBranches: string[];
  lastScannedAt: string | null;
  lastScanError: string | null;
}

/** A Git repository found on this computer. */
export interface LocalRepository {
  name: string;
  path: string;
  integrationBranches: string[];
  /** Key of the project it already belongs to. */
  registeredIn: string | null;
}

export interface ScanReport {
  repositoryId: number;
  repositoryName: string;
  newCommits: number;
  error: string | null;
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

export type NotificationStatus = 'PENDING' | 'IN_PROGRESS' | 'RESOLVED' | 'IGNORED';
export type CiState = 'PENDING' | 'SUCCESS' | 'FAILURE' | 'UNKNOWN';

export interface CiCheck {
  name: string;
  state: CiState;
  url: string | null;
  updatedAt: string;
}

export interface ChangeView {
  eventId: number;
  kind: 'MERGE' | 'REVERT' | 'DUPLICATE';
  status: 'ACTIVE' | 'REVERTED';
  repository: string;
  branch: string;
  sha: string;
  title: string;
  sourceBranch: string | null;
  author: PersonRef | null;
  committedAt: string;
  featureKey: string | null;
  featureName: string | null;
  modules: string[];
  files: number;
  linesAdded: number;
  linesDeleted: number;
  ci: { state: CiState; checks: CiCheck[] };
  duplicateOfEventId: number | null;
  revertsEventId: number | null;
  notifications: Partial<Record<NotificationStatus, number>>;
}

export interface ImpactReason {
  kind: string;
  featureKey: string | null;
  featureName: string | null;
  modules: string[];
  files: string[];
  branch: string | null;
  confirmation: Confirmation | null;
  detail: string;
}

export interface RequirementChange {
  id: number;
  projectId: number;
  featureId: number;
  featureKey: string;
  featureName: string;
  summary: string;
  reason: string | null;
  requestedBy: string | null;
  requirementVersion: string | null;
  recordedByPersonId: number | null;
  recordedByName: string | null;
  source: 'HARNESS' | 'MANUAL';
  tool: string | null;
  status: 'ACTIVE' | 'RETRACTED';
  retractNote: string | null;
  createdAt: string;
  version: number;
}

export type StageCode =
  | 'NOT_STARTED'
  | 'IN_DEVELOPMENT'
  | 'PARTLY_INTEGRATED'
  | 'INTEGRATED'
  | 'RELEASED'
  | 'DONE'
  | 'ARCHIVED';

export interface CreatedToken {
  info: { id: number; name: string; ownerEmail: string | null; createdAt: string };
  token: string;
}

export interface FeatureStage {
  code: StageCode;
  label: string;
  detail: string | null;
  blockers: string | null;
  openImpacts: number;
  lastActivityAt: string | null;
}

export interface TimelineEvent {
  at: string;
  kind: 'COMMIT' | 'MERGE' | 'PROGRESS' | 'REQUIREMENT' | 'IMPACT';
  title: string;
  detail: string | null;
  person: string | null;
  status: string | null;
  ref: string;
}

export interface FeatureTimeline {
  featureKey: string;
  featureName: string;
  stage: FeatureStage;
  events: TimelineEvent[];
}

export interface ChangeNotification {
  id: number;
  status: NotificationStatus;
  note: string | null;
  recipient: PersonRef;
  reasons: ImpactReason[];
  /** The merged change it is about; null for a requirement change. */
  change: ChangeView | null;
  requirement: RequirementChange | null;
  createdAt: string;
  updatedAt: string;
  version: number;
}

export interface NotificationTransition {
  from: NotificationStatus | null;
  to: NotificationStatus;
  actor: 'USER' | 'SYSTEM' | 'AI';
  actorPerson: PersonRef | null;
  note: string | null;
  at: string;
}

export interface SignedInUser {
  subject: string;
  name: string;
  email: string | null;
}

export interface SessionInfo {
  login: 'OFF' | 'OIDC';
  user: SignedInUser | null;
  loginUrl: string | null;
  logoutUrl: string | null;
  /** Runs on the person's own computer (--local). */
  local?: boolean;
  /** Can generate the demo project. */
  demo?: boolean;
}

/** Who is looking at the page. With login off people pick themselves; signed in, the server knows. */
export interface Viewer {
  signedIn: boolean;
  /** The person in this project with the signed-in email, or null when none commits with it yet. */
  personId: number | null;
  name?: string;
  email?: string | null;
  /** The server runs on this person's own computer. */
  local?: boolean;
}

export interface PersonInfo {
  id: number;
  projectId: number;
  displayName: string;
  primaryEmail: string;
  emails: string[];
  chatHandle?: string | null;
}

export type LookupIntent = 'OWNER' | 'RECENT' | 'DEPENDENTS' | 'OVERVIEW';

export interface LookupTarget {
  kind: 'FEATURE' | 'MODULE' | 'FILE';
  label: string;
  featureKey: string | null;
  repository: string | null;
  path: string | null;
  modules: string[];
}

export type LookupRole = 'FEATURE_OWNER' | 'TICKET_AUTHOR' | 'CODE_AUTHOR' | 'MAINTAINER' | 'CODEOWNER' | 'CONTRIBUTOR' | 'RECENT_MODIFIER';

/** Who to message, with everything needed to reach them directly in the team's own work chat. */
export interface LookupContact {
  personId: number;
  name: string;
  role: LookupRole;
  reason: string;
  email: string | null;
  chatName: string;
  chatHandle: string | null;
  chatUrl: string | null;
}

export interface LookupFeatureInfo {
  key: string;
  name: string;
  description: string | null;
  status: FeatureStatus;
  ownerName: string | null;
}

export interface LookupOwner {
  target: string;
  module: string | null;
  personId: number;
  name: string;
  email: string;
  role: LookupRole;
  score: number | null;
  confirmation: Confirmation | null;
  evidence: Record<string, unknown>;
}

export interface LookupRecentChange {
  target: string;
  repository: string;
  path: string;
  sha: string;
  authorName: string;
  authorEmail: string;
  personId: number | null;
  committedAt: string;
  title: string;
}

export interface LookupDependent {
  target: string;
  featureKey: string;
  featureName: string;
  ownerName: string | null;
  relation: 'DEPENDS_ON_TARGET' | 'USES_MODULE' | 'TARGET_DEPENDS_ON';
  via: string | null;
  confirmation: Confirmation;
}

export interface LookupResult {
  query: string;
  intent: LookupIntent;
  answer: string | null;
  targets: LookupTarget[];
  owners: LookupOwner[];
  recentChanges: LookupRecentChange[];
  dependents: LookupDependent[];
  hints: string[];
  contacts: LookupContact[];
  features: LookupFeatureInfo[];
}

export interface ContactSettings {
  chatName: string;
}

export type TestReasonKind =
  | 'CHANGED_IN_THIS_CHANGE'
  | 'TESTS_CHANGED_CLASS'
  | 'CO_CHANGED'
  | 'SAME_MODULE'
  | 'DEPENDENT_FEATURE';

export interface SuggestedTest {
  repository: string;
  path: string;
  module: string | null;
  name: string;
  score: number;
  reasons: { kind: TestReasonKind; detail: string }[];
}

export interface TestPlan {
  eventId: number;
  repository: string;
  sha: string;
  title: string;
  tests: SuggestedTest[];
  commands: { repository: string; module: string; command: string }[];
  notes: string[];
}

/** A business word the team taught the lookup ("汇率报价" → payments:fx-quote). */
export interface GlossaryTerm {
  id: number;
  term: string;
  kind: 'MODULE' | 'FEATURE';
  target: string;
  targetName: string | null;
  moduleId: number | null;
  featureId: number | null;
  createdByName: string | null;
  createdAt: string;
}

export interface OverviewRow {
  key: string;
  name: string;
  domainName: string | null;
  ownerName: string | null;
  stage: FeatureStage;
  latestProgress: { summary: string; nextSteps: string | null; personName: string | null; at: string } | null;
  activeRequirementChanges: number;
  latestRequirement: { summary: string; recordedByName: string | null; at: string } | null;
  attention: string[];
}

/** Where every feature of the project stands. */
export interface ProjectOverview {
  stageCounts: Partial<Record<StageCode, number>>;
  staleDays: number;
  features: OverviewRow[];
}
