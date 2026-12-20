export interface Plan {
  id: string;
  projectId: string;
  name: string;
  description: string;
  revisionCount: number;
  fileType: 'PDF' | 'DWG' | null;
}
export interface Revision {
  id: string;
  number: number;
  filename: string;
  message: string;
  author: string;
  createdAt: string;
  sizeBytes: number;
}
