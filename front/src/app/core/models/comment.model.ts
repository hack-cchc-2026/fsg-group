export interface Comment {
  id: string;
  revisionId: string | null;
  author: string;
  message: string;
  createdAt: string;
}