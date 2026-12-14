import type {
  AiSession,
  ChangeNotification,
  ChangeView,
  CodeRepository,
  Feature,
  FeatureDetail,
  FeatureMap,
  NotificationStatus,
  NotificationTransition,
  Project,
} from './types';

export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(path, {
    ...init,
    headers: { 'Content-Type': 'application/json', ...(init?.headers ?? {}) },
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
  projects: () => request<Project[]>('/api/v1/projects'),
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
  bootstrapDemo: () => request<unknown>('/api/v1/demo/bootstrap', { method: 'POST' }),
};
