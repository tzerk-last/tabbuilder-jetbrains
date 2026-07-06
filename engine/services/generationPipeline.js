// @ts-check
'use strict';

/**
 * GenerationPipeline
 * ---------------------------------------------------------------------------
 * Orquestación del flujo de creación de proyectos, EXTRAÍDA verbatim del
 * antiguo `TabBuilderViewProvider._handleCreate()` / `_handleCheckRequirements()`
 * (commands/createProjectCommand.js) para que cualquier interfaz — el webview
 * de VS Code o el bridge de JetBrains — ejecute exactamente el mismo código.
 *
 * Contrato:
 *  - La clase NO conoce ninguna UI. Recibe un emisor `post(msg)` por llamada
 *    (el transporte puede cambiar entre llamadas, p.ej. un webview recreado)
 *    y una función opcional `confirmRollback(path) → Promise<boolean>` por
 *    constructor. Si no se inyecta, `offerRollback` conserva su
 *    comportamiento actual (diálogo de VS Code).
 *  - Los nombres de mensaje provienen de shared/protocol.js (fuente única).
 *  - La dependencia fluye en un solo sentido: UI/bridge → pipeline → motor.
 */

const { buildProject, offerRollback } = require('./projectBuilder');
const { installDependencies, requiresInstall, preflight } = require('./dependencyInstaller');
const { validateProjectConfig } = require('../utils/validation');
const {
  getFramework,
  FRAMEWORKS,
  FRAMEWORK_CATEGORIES,
  PROJECT_TYPE_CATALOG,
  DEVOPS_CATALOG,
  DATABASE_CATALOG,
  FRAMEWORK_PROJECT_TYPES,
} = require('../frameworks/index');
const { FrameworkFactory } = require('../frameworks/FrameworkFactory');
const { RuntimeFacade } = require('../frameworks/RuntimeFacade');
const { logger } = require('./logger');
const { diagLog } = require('./diagLog'); // TEMP: instrumentation, see diagLog.js
const { PROTOCOL_VERSION, OUT, STEP, STEP_STATE } = require('../shared/protocol');

/** @typedef {(p: Record<string, any>) => void} PostFn */

class GenerationPipeline {
  /**
   * @param {Object} [deps]
   * @param {(projectPath: string) => Promise<boolean>} [deps.confirmRollback]
   *        Cómo preguntar al usuario si eliminar archivos parciales tras un
   *        fallo. Sin inyectar → offerRollback usa el diálogo de VS Code.
   * @param {RuntimeFacade} [deps.runtime] RuntimeFacade a reutilizar (opcional).
   */
  constructor(deps = {}) {
    this._confirmRollback = deps.confirmRollback;
    /** @type {RuntimeFacade | null} */
    this._runtime = deps.runtime || null;
    // Reentrancy guard: una segunda generación solapada con una en curso
    // intercalaría sus mensajes step/log contra el mismo post(). (Movido
    // sin cambios desde TabBuilderViewProvider._generating.)
    this._generating = false;
  }

  /** ¿Hay una generación en curso? (solo lectura, para las interfaces). */
  get generating() {
    return this._generating;
  }

  /**
   * RuntimeFacade perezoso y reutilizado para detección de herramientas
   * (System Status / Preflight). Nunca lo usa el pipeline de generación:
   * buildProject()/installDependencies() construyen el suyo, como siempre.
   * @returns {RuntimeFacade}
   */
  get runtime() {
    if (!this._runtime) this._runtime = new RuntimeFacade({ logger });
    return this._runtime;
  }

  /**
   * Catálogos que una interfaz necesita para construir su formulario.
   * Serializa los registros existentes (frameworks/index.js) sin duplicarlos.
   * @returns {Record<string, any>}
   */
  capabilities() {
    return {
      command: OUT.CAPABILITIES,
      protocol: PROTOCOL_VERSION,
      engine: { name: 'tabbuilder', version: require('../package.json').version },
      frameworks: Object.values(FRAMEWORKS).map((f) => ({
        id: f.id, name: f.name, icon: f.icon, lang: f.lang,
        description: f.description, version: f.version, port: f.port,
        enabled: f.enabled !== false,
      })),
      categories: FRAMEWORK_CATEGORIES,
      projectTypes: PROJECT_TYPE_CATALOG.filter((t) => t.enabled),
      frameworkProjectTypes: FRAMEWORK_PROJECT_TYPES,
      databases: DATABASE_CATALOG.filter((d) => d.enabled),
      devops: DEVOPS_CATALOG.filter((d) => d.enabled),
    };
  }

  /**
   * Preflight para el combo exacto framework/arquitectura que el usuario va
   * a generar. Extraído sin cambios de _handleCheckRequirements(): enruta al
   * mismo check que usaría buildProject() (v4 → EnvironmentValidator;
   * legacy → dependencyInstaller.preflight()). Solo lectura.
   * @param {Record<string, any>} project
   * @param {string | undefined} requestId  Eco verbatim para descartar respuestas obsoletas.
   * @param {PostFn} post
   */
  async checkRequirements(project, requestId, post) {
    const framework = getFramework(project.frameworkId);

    if (!framework) {
      post({ command: OUT.REQUIREMENTS_RESULT, requestId, project, ok: false, environment: { tools: [] } });
      return;
    }

    const result = FrameworkFactory.has(project.frameworkId, project.architectureId)
      ? this.runtime.environmentValidator.validateFrameworkTools(project.frameworkId, framework.lang)
      : preflight(framework.lang, project.frameworkId);

    post({
      command: OUT.REQUIREMENTS_RESULT,
      requestId,
      project,
      ok: result.ok,
      environment: { tools: result.checked },
    });
  }

  /**
   * Pipeline completo de creación. Cuerpo extraído verbatim de
   * _handleCreate() — misma lógica, mismos mensajes, mismo orden.
   * ┌──────────────────────────────────────────────────────────┐
   * │ 1. Validate inputs                                       │
   * │ 2. Build file structure  (fatal on failure + rollback)   │
   * │ 3. Install dependencies  (non-fatal — soft warn)         │
   * │ 4. Signal done                                           │
   * └──────────────────────────────────────────────────────────┘
   * @param {Record<string, any>} msg  Configuración del proyecto.
   * @param {PostFn} post
   */
  async create(msg, post) {
    if (this._generating) {
      post({ command: OUT.ERROR, text: 'Ya hay una generación en curso. Espera a que termine antes de iniciar otra.' });
      return;
    }
    this._generating = true;

    const { projectName, frameworkId, templateId, architectureId, database, devops, targetFolder } = msg;

    diagLog('pipeline:start', { projectName, frameworkId }); // TEMP: instrumentation

    // ── Guard: ensure the caller is always freed at the end ──────────────────
    let succeeded = false;
    let buildPath  = '';

    try {
      // ── 1. Validate ─────────────────────────────────────────────────────────
      const errors = validateProjectConfig({ name: projectName, frameworkId, targetFolder });
      if (errors) {
        post({ command: OUT.ERROR, text: errors.join('\n') });
        return;
      }

      const framework = getFramework(frameworkId);
      if (!framework) {
        post({ command: OUT.ERROR, text: `No se encontró el framework "${frameworkId}".` });
        return;
      }

      logger.startSession(projectName, frameworkId);

      // ── 2. Create file structure ─────────────────────────────────────────────
      post({ command: OUT.STEP, id: STEP.STRUCTURE, label: 'Creando la estructura del proyecto…', state: STEP_STATE.RUNNING });

      const buildResult = await buildProject({
        name: projectName, frameworkId,
        templateId:     templateId || 'standard',
        architectureId: architectureId || 'standard',
        database:       database        || 'none',
        devops:         devops          || 'none',
        targetFolder,
      }, {
        // Same message shape already used by the install-phase onOutput
        // below — v4 generators (Laravel/Spring Boot/ASP.NET) run real
        // commands (composer/curl/tar/dotnet) here.
        onOutput: (line) => post({ command: OUT.INSTALL_LOG, line }),
      });

      if (!buildResult.success) {
        post({ command: OUT.STEP, id: STEP.STRUCTURE, state: STEP_STATE.ERROR });
        post({ command: OUT.ERROR, text: buildResult.error || 'No se pudo crear el proyecto.' });

        // Offer rollback if any files were created before the failure
        if (buildResult.filesWritten.length > 0) {
          await offerRollback(buildResult.projectPath, this._confirmRollback);
        }
        return;
      }

      buildPath = buildResult.projectPath;
      diagLog('pipeline:buildProject:resolved', { success: buildResult.success, projectPath: buildResult.projectPath }); // TEMP
      post({ command: OUT.STEP, id: STEP.STRUCTURE, state: STEP_STATE.DONE });

      const devopsState = (devops && devops !== 'none') ? STEP_STATE.DONE : STEP_STATE.SKIP;
      post({ command: OUT.STEP, id: STEP.DEVOPS, label: 'Configurando archivos de DevOps…', state: devopsState });

      // ── 3. Install dependencies (non-fatal) ──────────────────────────────────
      if (requiresInstall(framework.lang)) {
        post({ command: OUT.STEP, id: STEP.INSTALL, label: 'Instalando dependencias…', state: STEP_STATE.RUNNING });

        const installResult = await installDependencies({
          projectPath: buildResult.projectPath,
          projectName,
          lang:        framework.lang,
          frameworkId,
          onStep:   (label, detail) => post({ command: OUT.INSTALL_STEP, label, detail: detail || '' }),
          onOutput: (line)          => post({ command: OUT.INSTALL_LOG, line }),
        });

        diagLog('pipeline:installDependencies:resolved', { ok: installResult.ok }); // TEMP

        if (!installResult.ok) {
          // Installation failure is non-fatal — project already exists on disk
          logger.warn(`Dependency install failed (non-fatal): ${installResult.error}`);
          post({ command: OUT.STEP, id: STEP.INSTALL, state: STEP_STATE.WARN });
          post({ command: OUT.STEP, id: STEP.VERIFY,  state: STEP_STATE.SKIP });

          succeeded = true;   // project IS on disk
          post({
            command: OUT.SUCCESS_WITH_WARNING,
            path:    buildResult.projectPath,
            warning: installResult.error || 'No fue posible instalar las dependencias.',
            manualCmd: installResult.manualCmd || '',
          });
          return;
        }

        post({ command: OUT.STEP, id: STEP.INSTALL, state: STEP_STATE.DONE });
      } else {
        post({ command: OUT.STEP, id: STEP.INSTALL, state: STEP_STATE.SKIP });
      }

      // ── 4. Done ──────────────────────────────────────────────────────────────
      post({ command: OUT.STEP, id: STEP.VERIFY, label: 'Verificando el proyecto…', state: STEP_STATE.DONE });
      succeeded = true;
      diagLog('pipeline:done', { projectPath: buildResult.projectPath }); // TEMP
      post({ command: OUT.SUCCESS, path: buildResult.projectPath });

    } catch (unexpected) {
      // ── Absolute safety net ───────────────────────────────────────────────
      // This catches bugs in our own code — synchronous throws, bad references, etc.
      // The caller MUST be unblocked regardless.
      const msg_ = unexpected instanceof Error ? unexpected.message : String(unexpected);
      logger.error(`Unhandled exception in GenerationPipeline.create: ${msg_}`);

      post({
        command: OUT.ERROR,
        text: `Ocurrió un error inesperado:\n${msg_}\n\nRevisa el canal de salida "TabBuilder" para más detalles.`,
      });

      // Offer rollback if we had started creating files
      if (!succeeded && buildPath) {
        try { await offerRollback(buildPath, this._confirmRollback); } catch (_) { /* intentional */ }
      }
    } finally {
      this._generating = false;
    }
  }
}

module.exports = { GenerationPipeline };
