import type { ProjectRole } from './project.model';

export type UserRole = ProjectRole | 'ADMIN';

export interface Profile {
  id: string;
  username: string;
  email: string;
  administrator: boolean;
  active: boolean;
  role: UserRole | null;
  phone?: string | null;
}

export interface WhatsappRecipient {
  id: string;
  username: string;
  role: UserRole | null;
  phone: string | null;
  status: 'READY' | 'INACTIVE' | 'NO_PHONE';
}

export interface AccountPage {
  content: Profile[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}
