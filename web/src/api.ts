import type {
  AiSession,
  ChangeNotification,
  ChangeView,
  CodeRepository,
  ContactSettings,
  Feature,
  FeatureDetail,
  FeatureMap,
  FeatureStage,
  CreatedToken,
  FeatureTimeline,
  GlossaryTerm,
  ProjectOverview,
  RequirementChange,
  NotificationStatus,
  NotificationTransition,
  LocalRepository,
  LookupResult,
  PersonInfo,
  Project,
  ScanReport,
  SessionInfo,
  TestPlan,
} from './types';

export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

/** The CSRF token Spring Security keeps in a cookie; signed-in pages echo it on every change. */
export function csrfToken(): string | null {
  const match = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='));
  return match ? decodeURIComponent(match.slice('XSRF-TOKEN='.length)) : null;
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const method = (init?.method ?? 'GET').toUpperCase();
  const csrf = method === 'GET' ? null : csrfToken();
  const res = await fetch(path, {
    ...init,
    headers: {
      'Content-Type': 'application/json',
      ...(csrf ? { 'X-XSRF-TOKEN': csrf } : {}),
      ...(init?.headers ?? {}),
    },
  });
  const text = await res.text();
  const body = text ? JSON.parse(text) : null;
  if (!res.ok) {
    const detail = body && typeof body === 'object' && 'detail' in body ? String(body.detail) : res.statusText;
    throw new ApiError(res.status, detail);
  }
  return body as T;
}

const p = encodeURIComponent;

export const api = {
  session: () => request<SessionInfo>('/api/v1/session'),
  /** The signed-in person in a project; null when nobody in it commits with the signed-in email yet. */
  me: (project: string) =>
    request<PersonInfo>(`/api/v1/projects/${p(project)}/me`).catch((e: unknown) => {
      if (e instanceof ApiError && e.status === 404) return null;
      throw e;
    }),
  /** Ends the session here and returns where to go next (the identity provider's sign-out page, or home). */
  logout: () =>
    request<{ redirect: string }>('/logout', { method: 'POST', headers: { Accept: 'application/json' } }),
  projects: () => request<Project[]>('/api/v1/projects'),
  createProject: (key: string, name: string) =>
    request<Project>('/api/v1/projects', { method: 'POST', body: JSON.stringify({ key, name }) }),
  registerRepository: (project: string, repository: { name: string; location: string; integrationBranches: string[] }) =>
    request<CodeRepository>(`/api/v1/projects/${p(project)}/repositories`, {
      method: 'POST',
      body: JSON.stringify(repository),
    }),
  updateIntegrationBranches: (id: number, integrationBranches: string[]) =>
    request<CodeRepository>(`/api/v1/repositories/${id}/integration-branches`, {
      method: 'PUT',
      body: JSON.stringify({ integrationBranches }),
    }),
  scanProject: (project: string) => request<ScanReport[]>(`/api/v1/projects/${p(project)}/scan`, { method: 'POST' }),
  /** Only on someone's own computer. */
  findLocalRepositories: (folder: string) => request<LocalRepository[]>(`/api/v1/local/repositories?folder=${p(folder)}`),
  featureMap: (project: string) => request<FeatureMap>(`/api/v1/projects/${p(project)}/map`),
  repositories: (project: string) => request<CodeRepository[]>(`/api/v1/projects/${p(project)}/repositories`),
  features: (project: string, ownerId?: number) =>
    request<Feature[]>(`/api/v1/projects/${p(project)}/features${ownerId ? `?owner=${ownerId}` : ''}`),
  feature: (project: string, key: string) =>
    request<FeatureDetail>(`/api/v1/projects/${p(project)}/features/${p(key)}`),
  confirmFeature: (project: string, key: string) =>
    request<Feature>(`/api/v1/projects/${p(project)}/features/${p(key)}/confirm`, { method: 'POST' }),
  confirmFeatureOwner: (project: string, key: string) =>
    request<Feature>(`/api/v1/projects/${p(project)}/features/${p(key)}/owner/confirm`, { method: 'POST' }),
  confirmOwnership: (id: number) => request<unknown>(`/api/v1/ownership/${id}/confirm`, { method: 'POST' }),
  rejectOwnership: (id: number) => request<unknown>(`/api/v1/ownership/${id}/reject`, { method: 'POST' }),
  aiSessions: (project: string, filter: { feature?: string; person?: number }) => {
    const q = new URLSearchParams();
    if (filter.feature) q.set('feature', filter.feature);
    if (filter.person) q.set('person', String(filter.person));
    const qs = q.toString();
    return request<AiSession[]>(`/api/v1/projects/${p(project)}/harness/sessions${qs ? `?${qs}` : ''}`);
  },
  changes: (project: string, limit = 30) => request<ChangeView[]>(`/api/v1/projects/${p(project)}/changes?limit=${limit}`),
  notifications: (project: string, filter: { recipient?: number; status?: NotificationStatus }) => {
    const q = new URLSearchParams();
    if (filter.recipient) q.set('recipient', String(filter.recipient));
    if (filter.status) q.set('status', filter.status);
    const qs = q.toString();
    return request<ChangeNotification[]>(`/api/v1/projects/${p(project)}/notifications${qs ? `?${qs}` : ''}`);
  },
  moveNotification: (
    id: number,
    version: number,
    change: { status: NotificationStatus; note?: string; actorPersonId?: number | null },
  ) =>
    request<ChangeNotification>(`/api/v1/notifications/${id}`, {
      method: 'PATCH',
      headers: { 'If-Match': String(version) },
      body: JSON.stringify(change),
    }),
  notificationHistory: (id: number) => request<NotificationTransition[]>(`/api/v1/notifications/${id}/history`),
  /** Posted, so a pasted stack trace fits. */
  lookup: (project: string, q: string) =>
    request<LookupResult>(`/api/v1/projects/${p(project)}/lookup`, { method: 'POST', body: JSON.stringify({ q }) }),
  people: (project: string) => request<PersonInfo[]>(`/api/v1/projects/${p(project)}/people`),
  contactSettings: () => request<ContactSettings>('/api/v1/contact'),
  setChatHandle: (project: string, personId: number, chatHandle: string) =>
    request<PersonInfo>(`/api/v1/projects/${p(project)}/people/${personId}/contact`, {
      method: 'PUT',
      body: JSON.stringify({ chatHandle }),
    }),
  lookupExamples: (project: string) => request<string[]>(`/api/v1/projects/${p(project)}/lookup/examples`),
  testPlan: (eventId: number) => request<TestPlan>(`/api/v1/changes/${eventId}/tests`),
  timeline: (project: string, key: string) =>
    request<FeatureTimeline>(`/api/v1/projects/${p(project)}/features/${p(key)}/timeline`),
  overview: (project: string) => request<ProjectOverview>(`/api/v1/projects/${p(project)}/overview`),
  featureStages: (project: string) => request<Record<string, FeatureStage>>(`/api/v1/projects/${p(project)}/feature-stages`),
  recordRequirementChange: (
    project: string,
    key: string,
    change: { summary: string; reason?: string; requestedBy?: string; requirementVersion?: string },
  ) =>
    request<RequirementChange>(`/api/v1/projects/${p(project)}/features/${p(key)}/requirement-changes`, {
      method: 'POST',
      body: JSON.stringify(change),
    }),
  retractRequirementChange: (id: number, note: string) =>
    request<RequirementChange>(`/api/v1/requirement-changes/${id}/retract`, {
      method: 'POST',
      body: JSON.stringify({ note }),
    }),
  /** A personal token for the signed-in person's AI tools; shown once. */
  createMyToken: () => request<CreatedToken>('/api/v1/me/tokens', { method: 'POST', body: '{}' }),
  glossary: (project: string) => request<GlossaryTerm[]>(`/api/v1/projects/${p(project)}/glossary`),
  addGlossaryTerm: (project: string, term: string, target: string) =>
    request<GlossaryTerm>(`/api/v1/projects/${p(project)}/glossary`, {
      method: 'POST',
      body: JSON.stringify({ term, target }),
    }),
  removeGlossaryTerm: (project: string, id: number) =>
    request<unknown>(`/api/v1/projects/${p(project)}/glossary/${id}`, { method: 'DELETE' }),
  bootstrapDemo: () => request<unknown>('/api/v1/demo/bootstrap', { method: 'POST' }),
};
