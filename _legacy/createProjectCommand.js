// @ts-check
'use strict';

const vscode = require('vscode');

const { getWebviewContent }                          = require('../ui/webview');
const { GenerationPipeline }                         = require('../services/generationPipeline');
const { logger }                                     = require('../services/logger');
const { diagLog }                                    = require('../services/diagLog'); // TEMP: instrumentation, see diagLog.js

// Curated subset of ToolDetector.TOOL_DEFINITIONS shown in the always-on
// System Status panel — informational, independent of any single framework.
const SYSTEM_STATUS_TOOLS = ['git', 'node', 'npm', 'python', 'php', 'composer', 'java', 'mvn', 'dotnet', 'docker'];

/**
 * Webview view provider for the TabBuilder panel. Owns the webview
 * lifecycle and routes its messages into the build/install services — the
 * webview itself (./ui/webview.js) only renders HTML and posts/receives
 * messages, it has no business logic.
 */
class TabBuilderViewProvider {
  /**
   * @param {vscode.Uri} extensionUri
   * @param {vscode.ExtensionContext} context
   */
  constructor(extensionUri, context) {
    this._extensionUri = extensionUri;
    this._context = context;
    /** @type {vscode.WebviewView | null} */
    this._view = null;
    this._resolveCount = 0; // TEMP: instrumentation — counts resolveWebviewView() calls
    // Orquestación compartida con el bridge de JetBrains. Sin confirmRollback
    // inyectado → offerRollback usa el diálogo modal de VS Code, como siempre.
    this._pipeline = new GenerationPipeline();
    // Last terminal message ('success' | 'successWithWarning' | 'error') for
    // the in-flight/last generation. postMessage() is silently dropped while
    // the webview is hidden (a VS Code guarantee, confirmed in an earlier
    // investigation), so if that happens the webview never learns the
    // pipeline finished. Replayed once the view becomes visible again.
    /** @type {Record<string, any> | null} */
    this._lastTerminalMessage = null;
  }

  /**
   * RuntimeFacade compartido para detección de herramientas (System Status,
   * Preflight). Es la MISMA instancia perezosa que usa el pipeline — antes
   * vivía aquí; ahora es propiedad del pipeline y el provider la reutiliza.
   * @returns {import('../frameworks/RuntimeFacade').RuntimeFacade}
   */
  _getRuntime() {
    return this._pipeline.runtime;
  }

  /** @param {vscode.WebviewView} webviewView */
  resolveWebviewView(webviewView) {
    this._resolveCount += 1;
    // TEMP: instrumentation — point (1): confirms whether/when VS Code
    // (re)constructs the webview context.
    diagLog('resolveWebviewView', { resolveCount: this._resolveCount, visible: webviewView.visible });

    this._view = webviewView;
    webviewView.webview.options = { enableScripts: true };
    webviewView.webview.html = getWebviewContent();
    webviewView.webview.onDidReceiveMessage(msg => this._onMessage(msg, webviewView));

    // TEMP: instrumentation — point (2)/(4): visibility transitions, to
    // correlate hidden/visible windows with lost messages.
    webviewView.onDidChangeVisibility(() => {
      diagLog('visibilityChange', { visible: webviewView.visible, resolveCount: this._resolveCount });
      if (webviewView.visible && this._lastTerminalMessage) {
        // The view can be disposed (not just hidden) between the visibility
        // check above and this call (e.g. user right-click > uncheck), in
        // which case postMessage() throws per the VS Code API contract.
        try {
          webviewView.webview.postMessage(this._lastTerminalMessage);
        } catch (err) {
          logger.warn(`postMessage (terminal replay) failed: ${err instanceof Error ? err.message : String(err)}`);
        }
      }
    });
    webviewView.onDidDispose(() => {
      diagLog('dispose', { resolveCount: this._resolveCount });
    });
  }

  /**
   * Routes all messages from the webview.
   * @param {Record<string, any>} msg
   * @param {vscode.WebviewView} view
   */
  async _onMessage(msg, view) {
    // TEMP: instrumentation — point (5): the webview acks every message it
    // actually receives and processes (see webview.js). If a 'success' is
    // posted but no matching ack ever arrives, the message never reached a
    // live listener.
    if (msg.command === 'debugAck') {
      diagLog('webviewAck', { original: msg.original, webviewTs: msg.ts, latencyMs: Date.now() - msg.ts, visible: view.visible });
      return;
    }

    const TERMINAL_COMMANDS = new Set(['success', 'successWithWarning', 'error']);
    const post = /** @param {object} p */ (p) => {
      if (TERMINAL_COMMANDS.has(p.command)) this._lastTerminalMessage = p;

      const sentAt = Date.now();
      const visibleAtSend = view.visible;
      // TEMP: instrumentation — point (3): postMessage() returns a
      // Thenable<boolean> that VS Code resolves to `false` when the message
      // could not be delivered (e.g. hidden webview). The original code
      // never read this value — we now log it without changing behavior.
      diagLog('postMessage:send', { command: p.command, visible: visibleAtSend, sentAt });
      // The view can be disposed between messages (e.g. the user right-click
      // > unchecks the webview while a generation/install is streaming
      // output) — postMessage() throws in that case per the VS Code API
      // contract. This must never bubble up and abort the pipeline.
      let thenable;
      try {
        thenable = view.webview.postMessage(p);
      } catch (err) {
        logger.warn(`postMessage (${p.command}) failed: ${err instanceof Error ? err.message : String(err)}`);
        return Promise.resolve(false);
      }
      Promise.resolve(thenable).then(delivered => {
        diagLog('postMessage:result', {
          command: p.command, delivered, visibleAtSend, visibleNow: view.visible,
          latencyMs: Date.now() - sentAt,
        });
      });
      return thenable;
    };

    switch (msg.command) {
      case 'pickFolder':         await this._handlePickFolder(post); break;
      case 'create':              await this._handleCreate(msg, post); break;
      case 'checkSystemStatus':   await this._handleCheckSystemStatus(post); break;
      case 'checkRequirements':   await this._handleCheckRequirements(msg, post); break;
      case 'openProject':
        // .then(undefined, ...) instead of try/catch: executeCommand can
        // reject (e.g. the folder was deleted after generation finished) —
        // previously unhandled, which surfaces as an "unhandled rejection"
        // in the extension host for no user-visible reason.
        vscode.commands.executeCommand('vscode.openFolder', vscode.Uri.file(msg.path), false)
          .then(undefined, (err) => logger.warn(`openProject failed: ${err}`));
        break;
      case 'openFolder':
        vscode.commands.executeCommand('revealFileInOS', vscode.Uri.file(msg.path))
          .then(undefined, (err) => logger.warn(`openFolder failed: ${err}`));
        break;
    }
  }

  /**
   * Always-on System Status panel — probes a curated, framework-independent
   * set of tools and streams results in as they resolve (rather than one
   * blocking batch) so the extension host stays responsive to other
   * messages between each spawnSync probe.
   * Read-only: never used by the generation pipeline itself.
   * @param {(p: object) => void} post
   */
  async _handleCheckSystemStatus(post) {
    const runtime = this._getRuntime();
    const tools = SYSTEM_STATUS_TOOLS.map((id) => {
      const meta = runtime.toolDetector.getToolMetadata(id);
      return { id, name: meta.name, available: false, version: null, installHint: meta.installHint, pending: true };
    });

    post({ command: 'systemStatus', environment: { os: process.platform, tools: [...tools] } });

    for (let i = 0; i < SYSTEM_STATUS_TOOLS.length; i++) {
      await new Promise((resolve) => setImmediate(resolve));
      const result = runtime.toolDetector.detect(SYSTEM_STATUS_TOOLS[i]);
      tools[i] = {
        id: result.id, name: result.name, available: result.available,
        version: result.version, installHint: result.installHint, pending: false,
      };
      post({ command: 'systemStatus', environment: { os: process.platform, tools: [...tools] } });
    }
  }

  /**
   * Preflight check for the exact framework/architecture combo the user is
   * about to generate. La lógica vive ahora en
   * GenerationPipeline.checkRequirements() (compartida con el bridge de
   * JetBrains); este método solo adapta la forma del mensaje del webview.
   * @param {Record<string, any>} msg
   * @param {(p: object) => void} post
   */
  async _handleCheckRequirements(msg, post) {
    // requestId: echoed back verbatim — lets the webview tell a stale
    // response apart from the current one. Ver pipeline para el detalle.
    await this._pipeline.checkRequirements(msg.project || {}, msg.requestId, post);
  }

  /** @param {(p: object) => void} post */
  async _handlePickFolder(post) {
    try {
      const selected = await vscode.window.showOpenDialog({
        canSelectFolders: true, canSelectFiles: false, openLabel: 'Selecciona la carpeta de destino',
      });
      if (selected && selected.length > 0) {
        post({ command: 'folderSelected', path: selected[0].fsPath });
      }
    } catch (err) {
      logger.error(`pickFolder failed: ${err}`);
    }
  }

  /**
   * Full project creation pipeline — la lógica completa (validar → build →
   * devops → install → verify, con rollback y red de seguridad) vive ahora
   * en GenerationPipeline.create(), compartida verbatim con el bridge de
   * JetBrains. Este método solo conserva las responsabilidades propias del
   * webview: resetear el replay de mensajes terminales al iniciar un run.
   *
   * @param {Record<string, any>} msg
   * @param {(p: object) => void} post
   */
  async _handleCreate(msg, post) {
    // Reset del replay SOLO si el run va a iniciar de verdad: si hay una
    // generación en curso el pipeline emite el error de reentrada y el
    // mensaje terminal previo debe conservarse (mismo orden que antes:
    // guard primero, reset después).
    if (!this._pipeline.generating) {
      this._lastTerminalMessage = null; // starting a new run — drop any stale terminal message from a previous one
    }
    await this._pipeline.create(msg, post);
  }
}

module.exports = { TabBuilderViewProvider };
