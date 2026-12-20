import { HttpErrorResponse } from '@angular/common/http';
import { inject } from '@angular/core';
import { RedirectCommand, ResolveFn, Router } from '@angular/router';
import { Api } from '../../../core/services/api.service';
import type { WorkspaceData } from '../models/workspace.model';

export const workspaceResolver: ResolveFn<WorkspaceData> = async (route, state) => {
  const api = inject(Api);
  const router = inject(Router);
  const deny = () => new RedirectCommand(router.createUrlTree(['/access-denied']));
  try {
    const [projects, favorites] = await Promise.all([api.projects(), api.favorites()]);
    const data: WorkspaceData = {
      projects, favorites, project: null, plans: [], members: [],
      plan: null, revisions: [], comments: [], userPage: null,
      screen: route.data['screen'] === 'users' ? 'users' : 'project'
    };
    if (data.screen === 'users') {
      data.userPage = await api.usersPage();
      return data;
    }

    const projectId = route.paramMap.get('projectId');
    if (!projectId) return data;
    const project = projects.find(candidate => candidate.id === projectId);
    if (!project) return deny();
    data.project = project;

    [data.plans, data.members] = await Promise.all([
      project.parentId ? api.plans(project.id) : Promise.resolve([]),
      project.canManage ? api.members(project.id) : Promise.resolve([])
    ]);

    const documentId = route.paramMap.get('documentId');
    if (documentId) {
      const plan = data.plans.find(candidate => candidate.id === documentId);
      if (!plan) return deny();
      data.plan = plan;
      [data.revisions, data.comments] = await Promise.all([api.revisions(plan.id), api.comments(plan.id)]);
    }
    return data;
  } catch (error) {
    if (error instanceof HttpErrorResponse) {
      if (error.status === 401) {
        return new RedirectCommand(router.createUrlTree(['/login'], { queryParams: { returnUrl: state.url } }));
      }
      if (error.status === 403 || error.status === 404) return deny();
    }
    return new RedirectCommand(router.createUrlTree(['/access-denied'], { queryParams: { reason: 'unavailable' } }));
  }
};
