export type ProjectRole = 'RESPONSIBLE' | 'ENGINEER' | 'SUPERVISOR' | 'FIELD' | 'STAKEHOLDER';
export interface Project {
  id: string;
  parentId: string | null;
  name: string;
  description: string;
  role: ProjectRole | 'ADMIN';
  canManage: boolean;
  canEditDocuments: boolean;
}
export interface Member { username: string; role: ProjectRole }