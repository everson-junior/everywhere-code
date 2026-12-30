// Types for the Live Coding module (plain CommonJS, bundled by esbuild into dist/extension.cjs).
import type * as vscode from 'vscode'

export interface LiveCodingHost {
  /** Runs inside Connect EveryWhere: the initial DSH sync waits for useDshSession(). */
  embedded?: boolean
}

export interface DshSession {
  baseUrl: string
  token?: string
}

export function activate(context: vscode.ExtensionContext, host?: LiveCodingHost): void
export function deactivate(): void
export function useDshSession(session: DshSession): Promise<void>
