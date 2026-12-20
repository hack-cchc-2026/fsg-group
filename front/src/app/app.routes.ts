import { Routes } from '@angular/router';
import { Workspace } from './features/workspace/pages/workspace.component';
import { AccessDenied } from './features/auth/pages/access-denied.component';
import { authGuard, guestGuard } from './core/guards/auth.guard';
import { Login } from './features/auth/pages/login.component';
import { projectGuard } from './core/guards/project.guard';
import { roleGuard } from './core/guards/role.guard';
import { workspaceResolver } from './features/workspace/resolvers/workspace.resolver';

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'projects' },
  { path: 'login', component: Login, canActivate: [guestGuard] },
  { path: 'access-denied', component: AccessDenied, canActivate: [authGuard] },
  { path: 'projects', pathMatch: 'full', component: Workspace, canActivate: [authGuard],
    resolve: { workspace: workspaceResolver } },
  { path: 'projects/:projectId/documents/:documentId', component: Workspace,
    canActivate: [authGuard, projectGuard], resolve: { workspace: workspaceResolver } },
  { path: 'projects/:projectId', component: Workspace,
    canActivate: [authGuard, projectGuard], resolve: { workspace: workspaceResolver } },
  { path: 'admin/users', component: Workspace, canActivate: [authGuard, roleGuard],
    data: { screen: 'users' }, resolve: { workspace: workspaceResolver } },
  { path: '**', redirectTo: 'projects' }
];