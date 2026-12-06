/**
 * Emacsclient invocation. Runs emacsclient with --eval and returns the result.
 */

import {
  buildTransportElisp,
  parseEmacsclientTransportOutput,
  parseEmacsclientError,
} from "./elisp.ts";

export interface EmacsclientOptions {
  /** Path to emacsclient binary. Default: "emacsclient" */
  binary?: string;
  /** Path to emacs binary used for daemon startup. Default: "emacs" */
  daemonBinary?: string;
  /** Socket name or path for the Emacs server. Default: from EMACS_SOCKET_NAME env. */
  socketName?: string;
  /** Timeout in milliseconds. Default: 10000 */
  timeout?: number;
  /** AbortSignal for cancellation */
  signal?: AbortSignal;
  /** exec function (injected for testability, defaults to pi.exec) */
  exec: (
    cmd: string,
    args: string[],
    opts?: { signal?: AbortSignal; timeout?: number }
  ) => Promise<{ stdout: string; stderr: string; code: number | null; killed?: boolean }>;
}

export interface EmacsclientResult {
  success: boolean;
  data?: unknown;
  error?: string;
}

/**
 * Parse EMACSCLIENT_TIMEOUT (milliseconds). Return undefined, so that callers keep
 * the default, when the value is absent or not a positive integer.
 */
export function timeoutFromEnv(value: string | undefined): number | undefined {
  if (value === undefined || !/^\s*\d+\s*$/.test(value)) return undefined;
  const ms = Number(value.trim());
  return Number.isSafeInteger(ms) && ms > 0 ? ms : undefined;
}

function socketArgs(options: EmacsclientOptions): string[] {
  const env = (globalThis as { [key: string]: unknown })["process"] as
    | { env?: Record<string, string | undefined> }
    | undefined;
  const socket = options.socketName ?? env?.env?.EMACS_SOCKET_NAME;
  return socket ? ["--socket-name", socket] : [];
}

/**
 * Ensure an Emacs server is reachable. If probing via emacsclient fails,
 * start `emacs --daemon` and poll until the server answers.
 */
export async function ensureEmacsServer(
  options: EmacsclientOptions
): Promise<boolean> {
  const binary = options.binary ?? "emacsclient";
  const daemonBinary = options.daemonBinary ?? "emacs";
  const timeout = options.timeout ?? 10000;
  const probeArgs = [...socketArgs(options), "-e", "t"];

  const probe = async () => {
    try {
      const result = await options.exec(binary, probeArgs, {
        signal: options.signal,
        timeout: Math.min(timeout, 2000),
      });
      return result.code === 0 && !result.killed;
    } catch {
      return false;
    }
  };

  if (await probe()) return true;

  try {
    await options.exec(daemonBinary, ["--daemon"], {
      signal: options.signal,
      timeout: Math.max(timeout, 15000),
    });
  } catch {
    return false;
  }

  for (let i = 0; i < 10; i++) {
    await new Promise((resolve) => setTimeout(resolve, 300));
    if (await probe()) return true;
  }
  return false;
}

/**
 * Evaluate an elisp expression via emacsclient and return the parsed result.
 */
export async function emacsEval(
  elisp: string,
  options: EmacsclientOptions
): Promise<EmacsclientResult> {
  return runEval(elisp, options, []);
}

/**
 * Create a new graphical frame, evaluate an elisp expression in it, and return
 * the parsed result without waiting for the frame to close.
 */
export async function emacsEvalInNewFrame(
  elisp: string,
  options: EmacsclientOptions
): Promise<EmacsclientResult> {
  return runEval(elisp, options, ["-c", "-n"]);
}

async function runEval(
  elisp: string,
  options: EmacsclientOptions,
  extraArgs: string[]
): Promise<EmacsclientResult> {
  const binary = options.binary ?? "emacsclient";
  const timeout = options.timeout ?? 10000;

  const args: string[] = [...socketArgs(options), ...extraArgs, "--eval", buildTransportElisp(elisp)];

  try {
    const result = await options.exec(binary, args, {
      signal: options.signal,
      timeout,
    });

    // pi.exec reports a process that it killed (timeout or abort) with code 0, and its
    // empty output would otherwise parse as a successful result.
    if (result.killed) {
      return {
        success: false,
        error: options.signal?.aborted
          ? "emacsclient was cancelled"
          : `emacsclient timed out after ${timeout} ms (set EMACSCLIENT_TIMEOUT to change)`,
      };
    }

    if (result.code !== 0) {
      return {
        success: false,
        error: parseEmacsclientError(result.stderr || result.stdout),
      };
    }

    const parsed = parseEmacsclientTransportOutput(result.stdout);
    return { success: true, data: parsed };
  } catch (err) {
    return {
      success: false,
      error: err instanceof Error ? err.message : String(err),
    };
  }
}
