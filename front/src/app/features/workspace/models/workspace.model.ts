import type { AccountPage } from '../../../core/models/user.model';
import type { Project, Member } from '../../../core/models/project.model';
import type { Plan, Revision } from '../../../core/models/plan.model';
import type { Comment } from '../../../core/models/comment.model';

export interface WorkspaceData {
  projects: Project[];
  favorites: Plan[];
  project: Project | null;
  plans: Plan[];
  members: Member[];
  plan: Plan | null;
  revisions: Revision[];
  comments: Comment[];
  userPage: AccountPage | null;
  screen: 'project' | 'users';
}
