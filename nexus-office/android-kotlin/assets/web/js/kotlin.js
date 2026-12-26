/* Agente IA, edicion Kotlin (app Android sin Python): marca las vistas que llegan en fases siguientes */
(() => {
  "use strict";
  const FASES = { 2: "fase 2", 3: "fase 3", 4: "fase 4" };
  let pendiente = {};
  const aviso = (v) => {
    const t = `Aún no disponible en la edición Kotlin: llega en la ${FASES[pendiente[v]] || "próxima fase"}.`;
    if (window.NexusUI) window.NexusUI.toast(t); else alert(t);
  };
  // las vistas pendientes no se abren: se avisa (captura, antes que los manejadores de app.js)
  document.addEventListener("click", (e) => {
    const b = e.target.closest("[data-view],[data-go]");
    if (!b) return;
    const v = b.dataset.view || b.dataset.go;
    if (pendiente[v]) { e.stopImmediatePropagation(); e.preventDefault(); aviso(v); }
  }, true);
  // un enlace con #vista de una vista pendiente vuelve al chat
  const revisar = () => { const v = location.hash.slice(1); if (pendiente[v]) { aviso(v); location.hash = "chat"; } };
  window.addEventListener("hashchange", revisar);
  const css = document.createElement("style");
  css.textContent = ".kt-pronto{opacity:.35;filter:grayscale(1)}.kt-pronto .tip::after{content:' · pronto'}";
  document.head.appendChild(css);
  fetch("/api/edicion").then((r) => r.json()).then((d) => {
    pendiente = d.pendiente || {};
    document.querySelectorAll("#rail button[data-view]").forEach((b) => {
      const v = b.dataset.view;
      if (pendiente[v]) { b.classList.add("kt-pronto"); b.removeAttribute("data-pri"); b.title = `Llega en la ${FASES[pendiente[v]]}`; }
    });
    // barra inferior del movil: chat, nucleo, agentes y modelos (las portadas)
    ["agents", "models"].forEach((v) => document.querySelector(`#rail button[data-view="${v}"]`)?.setAttribute("data-pri", ""));
    document.documentElement.dataset.edicion = "kotlin";
    revisar();
  }).catch(() => {});
})();
