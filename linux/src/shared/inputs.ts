export interface TaskInput {
  title: string
  notes?: string
  dueUtc?: number | null
  dueHasTime?: boolean
  remindAtUtc?: number | null
  projectId?: string | null
  urgent?: boolean
}
