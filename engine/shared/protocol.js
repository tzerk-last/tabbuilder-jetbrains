// @ts-check
'use strict';

/**
 * Protocolo compartido interfaz ⇄ motor.
 * ---------------------------------------------------------------------------
 * Fuente ÚNICA de verdad para los nombres de comandos/mensajes que viajan
 * entre cualquier interfaz (webview de VS Code, bridge de JetBrains, tests
 * headless) y el motor de TabBuilder.
 *
 * Reglas:
 *  - Este módulo NO tiene dependencias (ni del motor ni de ninguna UI), de
 *    modo que cualquier capa puede importarlo sin crear ciclos y la
 *    dirección de dependencia se mantiene en un solo sentido.
 *  - Los literales coinciden 1:1 con los que el webview de VS Code ya usa
 *    hoy (`step`, `installLog`, `success`, …). NO renombrar: hacerlo
 *    rompería la extensión de VS Code existente.
 *  - Cambios incompatibles en la forma de los mensajes ⇒ incrementar
 *    PROTOCOL_VERSION. Las interfaces deben validar la versión que reciben.
 */

/** Versión del protocolo de mensajes. */
const PROTOCOL_VERSION = 1;

/** Mensajes emitidos por el motor hacia la interfaz. */
const OUT = Object.freeze({
  /** Primer mensaje de una sesión `create`: identifica motor y protocolo. */
  READY: 'ready',
  /** Avance de un paso del pipeline: { id, label?, state }. */
  STEP: 'step',
  /** Sub-paso de la instalación de dependencias: { label, detail }. */
  INSTALL_STEP: 'installStep',
  /** Línea cruda de salida de un comando externo: { line }. */
  INSTALL_LOG: 'installLog',
  /** Error terminal user-facing: { text }. */
  ERROR: 'error',
  /** Generación completada: { path }. */
  SUCCESS: 'success',
  /** Proyecto en disco pero instalación fallida: { path, warning, manualCmd }. */
  SUCCESS_WITH_WARNING: 'successWithWarning',
  /** Resultado del preflight: { requestId, project, ok, environment }. */
  REQUIREMENTS_RESULT: 'requirementsResult',
  /** Catálogos para poblar la UI: { engine, frameworks, categories, … }. */
  CAPABILITIES: 'capabilities',
  /** El motor pregunta si debe eliminar archivos parciales: { path }. */
  ROLLBACK_OFFER: 'rollbackOffer',
});

/** Comandos que la interfaz envía al motor (argv del bridge o stdin). */
const IN = Object.freeze({
  CAPABILITIES: 'capabilities',
  CHECK: 'check',
  CREATE: 'create',
  /** Respuesta (por stdin) a un ROLLBACK_OFFER: { confirm: boolean }. */
  ROLLBACK_ANSWER: 'rollbackAnswer',
});

/** Ids de paso del pipeline, en el orden en que los muestra la UI. */
const STEP = Object.freeze({
  STRUCTURE: 'structure',
  DEVOPS: 'devops',
  INSTALL: 'install',
  VERIFY: 'verify',
});

/** Estados posibles de un paso. */
const STEP_STATE = Object.freeze({
  RUNNING: 'running',
  DONE: 'done',
  WARN: 'warn',
  ERROR: 'error',
  SKIP: 'skip',
});

module.exports = { PROTOCOL_VERSION, OUT, IN, STEP, STEP_STATE };
