import type { CellStatus, EvaluationGraphResult, EvaluationNode, EvaluationStep } from "./types.js";

const statuses: readonly CellStatus[] = ["pass", "fail", "inconclusive"];
const idPattern = /^[a-zA-Z_][a-zA-Z0-9_.-]{0,63}$/;
const MAX_NODES = 64;
const MAX_REASON = 500;

/** Snapshot the structure before invoking any check, including checks that mutate their input array. */
function compile(nodes: readonly EvaluationNode[]) {
  if (!Array.isArray(nodes) || !nodes.length || nodes.length > MAX_NODES) throw new TypeError(`Expected 1–${MAX_NODES} evaluation nodes.`);
  const byId = new Map<string, EvaluationNode>();
  for (const node of nodes) {
    if (!node || typeof node.id !== "string" || !idPattern.test(node.id)) throw new TypeError("Invalid evaluation node id.");
    if (byId.has(node.id)) throw new TypeError(`Duplicate evaluation node: ${node.id}`);
    if (typeof node.check !== "function") throw new TypeError(`Missing check for ${node.id}`);
    if (node.on !== undefined && (!node.on || typeof node.on !== "object" || Array.isArray(node.on))) throw new TypeError(`Invalid edges for ${node.id}`);
    const on: NonNullable<EvaluationNode["on"]> = { ...node.on };
    Object.setPrototypeOf(on, null);
    for (const [status, target] of Object.entries(on)) {
      if (!statuses.includes(status as CellStatus) || typeof target !== "string" || !idPattern.test(target)) throw new TypeError(`Invalid edge for ${node.id}`);
    }
    byId.set(node.id, { id: node.id, on, check: node.check });
  }
  const active = new Set<string>(), seen = new Set<string>();
  function visit(id: string): void {
    if (active.has(id)) throw new TypeError(`Cycle at evaluation node: ${id}`);
    if (seen.has(id)) return;
    const node = byId.get(id);
    if (!node) throw new TypeError(`Unknown evaluation node: ${id}`);
    active.add(id);
    for (const target of Object.values(node.on ?? {})) visit(target);
    active.delete(id);
    seen.add(id);
  }
  const ids = [...byId.keys()];
  visit(ids[0]!);
  if (seen.size !== ids.length) throw new TypeError(`Unreachable evaluation node: ${ids.find(id => !seen.has(id))}`);
  const topology = JSON.stringify([...byId.values()].map(node => [node.id, ...statuses.map(key => node.on?.[key])]));
  return { ids, byId, topology };
}

const validScore = (score: unknown): score is number => typeof score === "number" && Number.isFinite(score) && score >= 0 && score <= 1;

async function runCheck({ id, check }: EvaluationNode): Promise<EvaluationStep> {
  try {
    const raw = await check();
    const { pass, score, reason } = typeof raw === "object" && raw !== null ? raw : { pass: raw };
    if ((pass !== null && typeof pass !== "boolean") || (score != null && !validScore(score)) || (reason !== undefined && typeof reason !== "string")) {
      return { id, status: "inconclusive", reason: "Invalid check result" };
    }
    return {
      id, status: pass === null ? "inconclusive" : pass ? "pass" : "fail",
      ...(pass !== null && validScore(score) ? { score } : {}),
      ...(reason !== undefined ? { reason: reason.slice(0, MAX_REASON) } : {}),
    };
  } catch (error) {
    return { id, status: "inconclusive", reason: error instanceof Error ? error.message.slice(0, MAX_REASON) : "Check failed to run" };
  }
}

function replayStep(id: string, step: EvaluationStep | undefined): EvaluationStep {
  if (!step || step.id !== id || !statuses.includes(step.status)
    || (step.score !== undefined && (!validScore(step.score) || step.status === "inconclusive"))
    || (step.reason !== undefined && (typeof step.reason !== "string" || step.reason.length > MAX_REASON))) {
    throw new TypeError(`Invalid replay at evaluation node: ${id}`);
  }
  return { id, status: step.status, ...(step.score !== undefined ? { score: step.score } : {}), ...(step.reason !== undefined ? { reason: step.reason } : {}) };
}

export async function executeGraph(nodes: readonly EvaluationNode[], replay?: EvaluationGraphResult): Promise<EvaluationGraphResult> {
  const { ids, byId, topology } = compile(nodes);
  if (replay !== undefined && (!replay || replay.topology !== topology || !Array.isArray(replay.path))) throw new TypeError("Replay does not match the evaluation graph.");
  const path: EvaluationStep[] = [];
  let id: string | undefined = ids[0];
  while (id !== undefined) {
    const node: EvaluationNode = byId.get(id)!;
    const step: EvaluationStep = replay ? replayStep(id, replay.path[path.length]) : await runCheck(node);
    path.push(step);
    id = node.on?.[step.status];
  }
  const status = path[path.length - 1]!.status;
  if (replay && (path.length !== replay.path.length || status !== replay.status)) throw new TypeError("Replay does not match the evaluation result.");
  const visited = new Set(path.map(step => step.id));
  return { status, path, skipped: ids.filter(key => !visited.has(key)), topology };
}
