import type { AiSession, CodeRepository, Feature, FeatureDetail, FeatureMap, Project } from './types';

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
  bootstrapDemo: () => request<unknown>('/api/v1/demo/bootstrap', { method: 'POST' }),
};
