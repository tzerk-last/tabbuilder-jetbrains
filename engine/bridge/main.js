#!/usr/bin/env node
// @ts-check
'use strict';

/**
 * TabBuilder Bridge
 * ---------------------------------------------------------------------------
 * Punto de entrada HEADLESS del motor, pensado para el plugin de JetBrains
 * (o cualquier host que pueda lanzar un proceso Node).
 *
 *   Uso:
 *     node engine/bridge/main.js capabilities
 *     node engine/bridge/main.js check  '<json>'          # { frameworkId, architectureId }
 *     node engine/bridge/main.js create '<json>' [--no-input]
 *
 * Contratos:
 *  - stdout: EXCLUSIVAMENTE NDJSON — un mensaje del protocolo por línea,
 *    cada uno con el campo `protocol` (versión). Nada más escribe aquí.
 *  - stderr: logs internos del motor (el logger headless degrada a consola;
 *    aquí se redirige console.log → stderr ANTES de cargar el motor para
 *    garantizar la pureza de stdout).
 *  - stdin : respuestas de la interfaz (hoy solo IN.ROLLBACK_ANSWER).
 *  - exit  : 0 si el flujo terminó con SUCCESS / SUCCESS_WITH_WARNING /
 *            resultado emitido; 1 si terminó en ERROR o uso inválido.
 *
 * Arquitectura (dirección única de dependencias):
 *   bridge → GenerationPipeline → motor
 * El bridge NUNCA importa frameworks/, runtime/, services/projectBuilder…
 * Toda la lógica pasa por la clase GenerationPipeline.
 */

// ── Pureza de stdout ─────────────────────────────────────────────────────────
// Debe ejecutarse ANTES de cualquier require del motor: el logger headless y
// cualquier console.log accidental de un generador quedan redirigidos a stderr.
console.log = (...args) => console.error(...args);

const readline = require('readline');
const { GenerationPipeline } = require('../services/generationPipeline');
const { PROTOCOL_VERSION, IN, OUT } = require('../shared/protocol');

// ── Emisor NDJSON ────────────────────────────────────────────────────────────

/** @param {Record<string, any>} msg */
function emit(msg) {
  process.stdout.write(JSON.stringify({ protocol: PROTOCOL_VERSION, ...msg }) + '\n');
}

// ── stdin: respuestas de la interfaz ─────────────────────────────────────────

/** @type {((answer: Record<string, any>) => void) | null} */
let pendingAnswer = null;

function listenStdin() {
  const rl = readline.createInterface({ input: process.stdin, terminal: false });
  rl.on('line', (line) => {
    const trimmed = line.trim();
    if (!trimmed) return;
    let parsed;
    try {
      parsed = JSON.parse(trimmed);
    } catch (_) {
      console.error(`[bridge] línea stdin no es JSON válido, ignorada: ${trimmed}`);
      return;
    }
    if (parsed.command === IN.ROLLBACK_ANSWER && pendingAnswer) {
      const resolve = pendingAnswer;
      pendingAnswer = null;
      resolve(parsed);
    }
  });
}

/**
 * confirmRollback inyectado en el pipeline: emite ROLLBACK_OFFER por stdout
 * y espera un IN.ROLLBACK_ANSWER por stdin. Con --no-input responde false
 * (conservar archivos) sin preguntar — útil para CI/tests.
 * @param {boolean} noInput
 * @returns {(projectPath: string) => Promise<boolean>}
 */
function makeConfirmRollback(noInput) {
  return (projectPath) => {
    if (noInput) return Promise.resolve(false);
    emit({ command: OUT.ROLLBACK_OFFER, path: projectPath });
    return new Promise((resolve) => {
      pendingAnswer = (answer) => resolve(answer.confirm === true);
    });
  };
}

// ── Helpers ──────────────────────────────────────────────────────────────────

/**
 * @param {string | undefined} raw
 * @returns {Record<string, any> | null}
 */
function parseJsonArg(raw) {
  if (!raw) return null;
  try {
    const v = JSON.parse(raw);
    return (v && typeof v === 'object') ? v : null;
  } catch (_) {
    return null;
  }
}

function usage() {
  console.error('Uso: node engine/bridge/main.js <capabilities|check|create> [json] [--no-input]');
}

// ── Main ─────────────────────────────────────────────────────────────────────

async function main() {
  const argv = process.argv.slice(2);
  const cmd = argv[0];
  const noInput = argv.includes('--no-input');
  const jsonArg = argv.find((a, i) => i > 0 && !a.startsWith('--'));

  switch (cmd) {
    case IN.CAPABILITIES: {
      const pipeline = new GenerationPipeline();
      emit(pipeline.capabilities());
      return 0;
    }

    case IN.CHECK: {
      const project = parseJsonArg(jsonArg);
      if (!project) {
        emit({ command: OUT.ERROR, text: 'check requiere un argumento JSON: {"frameworkId":"…","architectureId":"…"}' });
        return 1;
      }
      const pipeline = new GenerationPipeline();
      await pipeline.checkRequirements(project, project.requestId, emit);
      // exit 0 = el check se ejecutó (ok/fail viaja en el mensaje, no en el exit code)
      return 0;
    }

    case IN.CREATE: {
      const config = parseJsonArg(jsonArg);
      if (!config) {
        emit({ command: OUT.ERROR, text: 'create requiere un argumento JSON con la configuración del proyecto.' });
        return 1;
      }
      listenStdin();
      emit({ command: OUT.READY, engine: 'tabbuilder', pid: process.pid });

      const pipeline = new GenerationPipeline({ confirmRollback: makeConfirmRollback(noInput) });

      let exitCode = 1; // pesimista: solo un terminal de éxito lo baja a 0
      await pipeline.create(config, (m) => {
        if (m.command === OUT.SUCCESS || m.command === OUT.SUCCESS_WITH_WARNING) exitCode = 0;
        emit(m);
      });
      return exitCode;
    }

    default:
      usage();
      return 1;
  }
}

main()
  .then((code) => process.exit(code))
  .catch((err) => {
    // Red de seguridad absoluta: incluso un throw síncrono del arranque
    // produce un mensaje de protocolo válido antes de salir.
    emit({ command: OUT.ERROR, text: `Fallo inesperado del bridge: ${err instanceof Error ? err.message : String(err)}` });
    process.exit(1);
  });
