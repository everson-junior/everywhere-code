/**
 * Status of the Connect EveryWhere runtime process.
 */
export type HarnessStatus =
  | 'stopped'
  | 'starting'
  | 'running'
  | 'error'
  | 'not_installed'
  | 'installing'

/**
 * Information about the currently running Connect EveryWhere instance.
 */
export interface HarnessInfo {
  status: HarnessStatus
  url?: string
  port?: number
  pid?: number
  error?: string
}

/**
 * Extension runtime configuration resolved from workspace settings and env.
 */
export interface ExtensionConfig {
  dshPath: string
  projectPath: string
  port: number
  profile: string
  autoStart: boolean
  apiKey: string
  baseUrl: string
}
