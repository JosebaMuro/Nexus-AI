/* Agente IA — Avatares animados con formato Muse (sistema de avatares de «9000 tokens»): un avatar por agente.
 * Pestaña AVATARES (asignar, crear, importar, exportar y editar cada avatar: estados, aspecto, imagen, ojos y boca,
 * clips propios) y el avatar animado del chat (NexusMuse), que cambia de clip segun lo que hace el agente.
 * Usa window.NexusUI (api, toast, esc, guard). */
(() => {
  "use strict";
  const $ = (s, r = document) => r.querySelector(s);
  const $$ = (s, r = document) => [...r.querySelectorAll(s)];
  const UI = () => window.NexusUI;
  const esc = (s) => UI().esc(s);
  const api = (...a) => UI().api(...a);
  const toast = (...a) => UI().toast(...a);
  const guard = (fn) => UI().guard(fn);
  const S = { d: null, ed: null, estado: "idle", marcas: null, marcando: 0 };
  const ORIGEN = { agente: "del agente", retrato: "dibujado", imagen: "de imagen", paquete: "paquete Muse" };
  const PEINADOS = ["corto", "media melena", "moño", "de punta", "melena larga", "rizado"];

  const esVideo = (url) => /\.(mp4|webm|mov|m4v)(\?|$)/i.test(url || "");
  /* imagen o video en bucle, sin sonido */
  function medio(url, poster) {
    if (!url) return poster ? `<img src="${esc(poster)}" alt="">` : "";
    return esVideo(url) ? `<video src="${esc(url)}" ${poster ? `poster="${esc(poster)}"` : ""} autoplay loop muted playsinline></video>`
      : `<img src="${esc(url)}" alt="" loading="lazy">`;
  }
  /* miniatura ligera (96 px, 192 en pantallas densas) en lugar de la imagen grande: con muchos agentes carga al
   * instante; si el servidor es anterior y no la tiene, la imagen fija */
  const mini = (a) => (a && (devicePixelRatio > 1.4 ? a.miniatura2x : a.miniatura)) || (a && a.imagen) || "";
  const porId = (id) => (S.d ? S.d.avatares.find((a) => a.id === id) : null);
  const opciones = (sel, vacio) => (vacio ? `<option value="">${esc(vacio)}</option>` : "") +
    S.d.avatares.map((a) => `<option value="${esc(a.id)}" ${a.id === sel ? "selected" : ""}>${esc(a.nombre)}</option>`).join("");

  /* ------------------------------------------------------------ pestaña */
  function pintar(d) {
    S.d = d;
    $("#avm-info").textContent = `${d.avatares.length} avatares · clips en ${d.formato === "auto" ? (d.ffmpeg ? "MP4" : "GIF") : d.formato.toUpperCase()}${d.ffmpeg ? "" : " (sin ffmpeg)"}`;
    $("#avm-agentes").innerHTML = d.agentes.map((ag) => {
      const a = porId(ag.avatar) || {};
      return `<div class="avm-ag"><div class="th" data-hover="${esc(a.estados ? a.estados.idle : "")}" data-still="${esc(mini(a))}">${medio("", mini(a))}</div>
        <b style="color:${esc(ag.color)}">${esc(ag.icono)} ${esc(ag.nombre)}</b>
        <select class="input" data-asig="${esc(ag.id)}">${opciones(ag.avatar)}</select>
        <button class="btn sm" data-editar="${esc(ag.avatar)}">EDITAR</button></div>`;
    }).join("");
    const fila = $("#avm-mini-zip"); if (fila) fila.parentElement.hidden = !d.miniaturas;   // la app Kotlin aun no las hace
    $("#avm-ia").innerHTML = opciones(d.ia, "El del agente que contesta");
    $("#avm-yo").innerHTML = opciones(d.yo, "Al azar");
    $("#avm-grid").innerHTML = d.avatares.map((a) => `<div class="avm-card" data-editar="${esc(a.id)}">
        <div class="th" data-hover="${esc(a.estados.idle || "")}" data-still="${esc(mini(a))}">${medio("", mini(a))}</div>
        <b>${esc(a.nombre)}</b><small>${esc(ORIGEN[a.origen] || a.origen)}${a.editado ? " · retocado" : ""}</small></div>`).join("")
      || '<span class="muted">Aún no hay avatares.</span>';
    // al pasar por encima se ve el clip en reposo; en reposo solo la imagen fija (ligero con muchos agentes)
    $$("[data-hover]").forEach((th) => {
      th.onmouseenter = () => { if (th.dataset.hover) th.innerHTML = medio(th.dataset.hover, th.dataset.still); };
      th.onmouseleave = () => { th.innerHTML = medio("", th.dataset.still); };
    });
    $$("[data-asig]").forEach((s) => (s.onchange = guard(async () => { pintar(await api("/api/avatares-animados/asignar", { body: { avatar: s.value, quien: `agente:${s.dataset.asig}` } })); refrescarEscenas(); toast("Avatar asignado"); })));
    $$("[data-editar]").forEach((b) => (b.onclick = (ev) => { ev.stopPropagation(); abrir(b.dataset.editar); }));
  }
  async function cargar() { pintar(await api("/api/avatares-animados")); }
  function refrescarEscenas() { if (window.__lounge || window.__offices) { const L = UI().loaders; if (L && L.lounge && UI().view() === "lounge") L.lounge(); } window.__avmEscena = null; }

  /* ------------------------------------------------------------ editor de un avatar */
  function abrir(id) {
    const a = porId(id); if (!a) return;
    S.ed = a; S.estado = "idle"; S.marcas = a.marcas ? { ...a.marcas } : null; S.marcando = 0;
    $("#avm-d-title").textContent = a.nombre.toUpperCase();
    editor();
    const dlg = $("#avm-dialog"); if (!dlg.open) dlg.showModal();
  }
  function reproducir() {
    const a = S.ed, p = $("#avm-player");
    p.innerHTML = medio(a.estados[S.estado], a.imagen) + marcasHtml();
    $$("#avm-estados button").forEach((b) => b.classList.toggle("on", b.dataset.est === S.estado));
  }
  function marcasHtml() {
    if (!S.marcas || !S.marcando && !S.verMarcas) return "";
    const m = S.marcas, pts = [[m.lx, m.ly], [m.rx, m.ry], [m.mx, m.my]].filter((q) => q[0] != null);
    return pts.map(([x, y]) => `<span class="mk" style="left:${x * 100}%;top:${y * 100}%"></span>`).join("");
  }
  function editor() {
    const a = S.ed, d = S.d, asp = a.aspecto || {};
    const col = (k, l) => `<label>${l}<input type="color" data-asp="${k}" value="${esc(asp[k] || "#888888")}"></label>`;
    const chk = (k, l) => `<label style="flex-direction:row;align-items:center;gap:6px"><input type="checkbox" data-asp="${k}" ${asp[k] ? "checked" : ""}>${l}</label>`;
    const usado = d.agentes.filter((ag) => ag.avatar === a.id).map((ag) => esc(ag.nombre)).join(", ");
    $("#avm-d-body").innerHTML = `
      <div>
        <div class="avm-player" id="avm-player"></div>
        <div class="avm-estados" id="avm-estados">${d.estados.map((e) => `<button class="avm-est" data-est="${e}" title="${e}">${a.miniaturas && a.miniaturas[e] ? `<img src="${esc(a.miniaturas[e])}" alt="" loading="lazy">` : ""}<span>${esc(d.etiquetas[e] || e)}</span></button>`).join("")}</div>
        <div class="avm-minis" ${a.miniatura ? "" : "hidden"}><span class="muted">Miniaturas</span>
          <a class="btn sm" href="${esc((a.miniatura || "").replace(/lado=\d+/, "lado=256"))}&formato=png&descargar=1" download title="PNG de 256 px con su fondo">256 PX</a>
          <a class="btn sm" href="${esc((a.miniatura || "").replace(/lado=\d+/, "lado=512"))}&formato=png&descargar=1" download title="PNG de 512 px con su fondo">512 PX</a>
          <a class="btn sm" href="${esc(a.recorte || "")}&descargar=1" download title="El personaje sin fondo (PNG transparente)">SIN FONDO</a>
          <a class="btn sm" href="/api/avatares-animados/miniaturas.zip?ids=${encodeURIComponent(a.id)}" download title="Todas sus miniaturas, una por estado, en un ZIP">TODAS (.zip)</a></div>
        <p class="muted" style="font-size:.75rem;margin:8px 0 0">${usado ? `Lo usa: <b>${usado}</b>. ` : ""}${a.origen === "imagen" || a.cara ? "En el salón y en los despachos se le ve con esta cara y los colores de la imagen." : "En el salón y en los despachos se le ve con este mismo aspecto."}</p>
      </div>
      <div class="col" style="gap:10px">
        <div class="row" style="flex-wrap:wrap"><span class="muted">Asignar a</span><select class="input" id="avm-para" style="width:auto;flex:1">${d.agentes.map((ag) => `<option value="agente:${esc(ag.id)}" ${ag.avatar === a.id || a.agente === ag.id ? "selected" : ""}>${esc(ag.nombre)}</option>`).join("")}<option value="ia">La IA en el chat (todos)</option><option value="yo">Tu personaje</option></select><button class="btn sm primary" id="avm-asignar">ASIGNAR</button></div>
        <div class="row"><input class="input" id="avm-nombre" value="${esc(a.nombre)}" maxlength="60" style="flex:1"><button class="btn sm" id="avm-renombrar">RENOMBRAR</button></div>
        ${Object.keys(asp).length ? `<div><h3 style="margin:0 0 6px">Aspecto <span class="sub">${a.origen === "imagen" || a.cara ? "colores sacados de la imagen" : "se redibuja con cada cambio"}</span></h3>
          <div class="avm-form">
            <label>Sexo<select class="input" data-asp="sexo"><option value="mujer" ${asp.sexo === "mujer" ? "selected" : ""}>Mujer</option><option value="hombre" ${asp.sexo === "hombre" ? "selected" : ""}>Hombre</option></select></label>
            <label>Peinado<select class="input" data-asp="peinado">${PEINADOS.map((n, i) => `<option value="${i}" ${+asp.peinado === i ? "selected" : ""}>${n}</option>`).join("")}</select></label>
            <label>Ropa<select class="input" data-asp="conjunto">${d.conjuntos.map((c) => `<option ${asp.conjunto === c ? "selected" : ""}>${c}</option>`).join("")}</select></label>
            ${col("piel", "Piel")}${col("pelo", "Pelo")}${col("ropa", "Color de la ropa")}${col("pantalon", "Pantalón")}${col("ojos", "Ojos")}${col("fondo", "Fondo")}
            ${chk("gafas", "Gafas")}${chk("barba", "Barba")}${chk("pendientes", "Pendientes")}${chk("corbata", "Corbata")}
          </div>
          <div class="row" style="margin-top:6px"><button class="btn sm primary" id="avm-aspecto">APLICAR ASPECTO</button></div></div>` : ""}
        <div class="row" style="flex-wrap:wrap"><button class="btn sm" id="avm-imagen">${a.imagen ? "CAMBIAR IMAGEN" : "PONER IMAGEN"}</button><input type="file" id="avm-imagen-f" accept="image/*" hidden>
          ${a.origen === "imagen" || a.cara ? `<button class="btn sm" id="avm-marcar" title="Pulsa el ojo izquierdo, el derecho y la boca para que parpadee y hable">MARCAR OJOS Y BOCA</button>` : ""}
          ${a.origen !== "paquete" ? `<button class="btn sm" id="avm-rehacer">REHACER ANIMACIONES</button>` : ""}</div>
        <div><h3 style="margin:0 0 6px">Clips por estado <span class="sub">los que faltan usan otro de respaldo</span></h3>
          <table class="avm-clips">${d.estados.map((e) => {
            const propio = a.propios.includes(e), osc = a.oscuros.includes(e);
            const resp = d.respaldo[e] ? `usa el de «${esc(d.etiquetas[d.respaldo[e]])}»` : "";
            return `<tr><td>${esc(d.etiquetas[e])}</td><td class="muted">${propio ? "clip propio" : a.origen !== "paquete" ? "generado" : resp}${osc ? " · oscuro" : ""}</td>
              <td style="white-space:nowrap"><button class="btn sm" data-subir="${e}">SUBIR</button>${propio ? ` <button class="btn sm danger" data-quitar="${e}">✕</button>` : ""}</td></tr>`;
          }).join("")}</table><input type="file" id="avm-clip-f" accept="video/mp4,video/webm,image/gif,image/webp" hidden></div>
        <div class="row" style="flex-wrap:wrap"><a class="btn sm" href="/api/avatares-animados/${encodeURIComponent(a.id)}/exportar" download>EXPORTAR (.zip Muse)</a>
          <button class="btn sm danger" id="avm-borrar">${a.origen === "agente" ? "VOLVER AL ORIGINAL" : "BORRAR"}</button></div>
      </div>`;
    reproducir();
    $$("#avm-estados button").forEach((b) => (b.onclick = () => { S.estado = b.dataset.est; reproducir(); }));
    const on = (sel, fn) => { const el = $(sel); if (el) el.onclick = guard(fn); };
    const tras = async (d2, msg) => { pintar(d2); S.ed = porId(a.id) || S.ed; if (porId(a.id)) editor(); else $("#avm-dialog").close(); refrescarEscenas(); if (msg) toast(msg); };
    on("#avm-asignar", async () => tras(await api("/api/avatares-animados/asignar", { body: { avatar: a.id, quien: $("#avm-para").value } }), "Avatar asignado"));
    on("#avm-renombrar", async () => tras(await api(`/api/avatares-animados/${a.id}`, { body: { nombre: $("#avm-nombre").value } }), "Renombrado"));
    on("#avm-aspecto", async () => {
      const asp2 = {};
      $$("[data-asp]").forEach((el) => { asp2[el.dataset.asp] = el.type === "checkbox" ? el.checked : el.dataset.asp === "peinado" ? +el.value : el.value; });
      toast("Redibujando…");
      await tras(await api(`/api/avatares-animados/${a.id}`, { body: { aspecto: asp2 } }), "Aspecto aplicado");
    });
    on("#avm-rehacer", async () => tras(await api(`/api/avatares-animados/${a.id}`, { body: { rehacer: true } }), "Las animaciones se rehacen al verlas"));
    on("#avm-imagen", () => $("#avm-imagen-f").click());
    const fi = $("#avm-imagen-f"); if (fi) fi.onchange = guard(async () => {
      if (!fi.files[0]) return; const fd = new FormData(); fd.append("imagen", fi.files[0]);
      await tras(await api(`/api/avatares-animados/${a.id}/imagen`, { body: fd }), "Imagen cambiada");
    });
    on("#avm-marcar", () => {
      S.marcas = {}; S.marcando = 1; S.verMarcas = true; $("#avm-player").classList.add("marcando");
      toast("Pulsa el ojo izquierdo (en la imagen), luego el derecho y luego la boca");
      S.estado = "idle"; $("#avm-player").innerHTML = medio("", a.imagen);
    });
    $("#avm-player").onclick = guard(async (ev) => {
      if (!S.marcando) return;
      const r = ev.currentTarget.getBoundingClientRect(), x = (ev.clientX - r.left) / r.width, y = (ev.clientY - r.top) / r.height;
      const k = [["lx", "ly"], ["rx", "ry"], ["mx", "my"]][S.marcando - 1];
      S.marcas[k[0]] = +x.toFixed(4); S.marcas[k[1]] = +y.toFixed(4);
      ev.currentTarget.innerHTML = medio("", a.imagen) + marcasHtml();
      if (++S.marcando > 3) {
        S.marcando = 0; $("#avm-player").classList.remove("marcando"); S.verMarcas = false;
        await tras(await api(`/api/avatares-animados/${a.id}`, { body: { marcas: S.marcas } }), "Ojos y boca guardados: ya parpadea y habla");
      }
    });
    let estClip = "";
    $$("[data-subir]").forEach((b) => (b.onclick = () => { estClip = b.dataset.subir; $("#avm-clip-f").click(); }));
    $("#avm-clip-f").onchange = guard(async () => {
      const f = $("#avm-clip-f").files[0]; if (!f || !estClip) return;
      const fd = new FormData(); fd.append("clip", f); fd.append("oscuro", "false");
      await tras(await api(`/api/avatares-animados/${a.id}/clip/${estClip}`, { body: fd }), "Clip puesto");
    });
    $$("[data-quitar]").forEach((b) => (b.onclick = guard(async () => tras(await api(`/api/avatares-animados/${a.id}/clip/${b.dataset.quitar}`, { method: "DELETE" }), "Clip quitado"))));
    on("#avm-borrar", async () => {
      if (!confirm(a.origen === "agente" ? "¿Volver al avatar original de este agente?" : "¿Borrar este avatar? Los agentes que lo usen vuelven al suyo.")) return;
      await tras(await api(`/api/avatares-animados/${a.id}`, { method: "DELETE" }), a.origen === "agente" ? "Avatar restablecido" : "Avatar borrado");
    });
  }

  /* ------------------------------------------------------------ crear e importar */
  function crear() {
    $("#avm-c-agente").innerHTML = `<option value="">Ninguno (solo a la biblioteca)</option>` + S.d.agentes.map((ag) => `<option value="${esc(ag.id)}">${esc(ag.nombre)}</option>`).join("");
    $("#avm-c-img").value = ""; $("#avm-c-pet").value = ""; $("#avm-c-nombre").value = "";
    $("#avm-crear-dialog").showModal();
  }
  async function crearOk() {
    const fd = new FormData(), img = $("#avm-c-img").files[0], ag = $("#avm-c-agente").value;
    if (img) fd.append("imagen", img);
    fd.append("peticion", $("#avm-c-pet").value.trim()); fd.append("nombre", $("#avm-c-nombre").value.trim()); fd.append("agente", ag);
    const agente = S.d.agentes.find((x) => x.id === ag); if (agente) fd.append("color", agente.color);
    $("#avm-c-ok").disabled = true; toast(img ? "Animando la imagen…" : $("#avm-c-pet").value.trim() ? "La IA está dibujando la imagen…" : "Dibujando el personaje…");
    try { const r = await api("/api/avatares-animados/crear", { body: fd }); $("#avm-crear-dialog").close(); pintar(r); refrescarEscenas(); abrir(r.avatar.id); toast("Avatar creado"); }
    finally { $("#avm-c-ok").disabled = false; }
  }
  async function importar(files) {
    if (!files.length) return;
    const fd = new FormData(); for (const f of files) fd.append("ficheros", f, f.name);
    const r = await api("/api/avatares-animados/importar", { body: fd });
    pintar(r); toast(`${r.importados.length} avatar${r.importados.length === 1 ? "" : "es"} importado${r.importados.length === 1 ? "" : "s"}`);
  }

  /* ------------------------------------------------------------ avatar animado del chat */
  const ESTADO_CHAT = { idle: "idle", listening: "idle", thinking: "working", speaking: "working", tool: "making_something" };
  class MuseAvatar {
    constructor(wrap) {
      this.wrap = wrap; this.el = document.createElement("div"); this.el.className = "avm-chat"; wrap.appendChild(this.el);
      this.agent = ""; this.state = "waking"; this.once = null; this.d = null;
      api("/api/avatares-animados").then((d) => { this.d = d; this._show(); }).catch(() => {});
      this.once = setTimeout(() => { this.once = null; this.state = "idle"; this._show(); }, 4000);
    }
    _avatar() {
      const d = this.d; if (!d) return null;
      const id = d.ia || (d.agentes.find((ag) => ag.id === (this.agent || "nexus")) || d.agentes[0] || {}).avatar;
      return d.avatares.find((a) => a.id === id) || null;
    }
    _show() {
      const a = this._avatar(); if (!a) return;
      const url = a.estados[this.state] || a.estados.idle || "";
      if (this.url === url) return; this.url = url;
      this.el.innerHTML = medio(url, a.imagen);
    }
    setAgent(id) { if (id && id !== this.agent) { this.agent = id; this.url = null; this._show(); } }
    setState(s) {
      const st = ESTADO_CHAT[s] || "idle";
      if (st === "idle" && (this.state === "working" || this.state === "making_something")) {   // al terminar: ¡hecho!, una vez
        this.state = "milestone_level_up"; this._show(); clearTimeout(this.once);
        this.once = setTimeout(() => { this.once = null; this.state = "idle"; this._show(); }, 4000); return;
      }
      if (this.once && st === "idle") return;
      clearTimeout(this.once); this.once = null; this.state = st; this._show();
    }
    setLevel() {}
    update() {}
    setAccent() {}
    destroy() { clearTimeout(this.once); this.el.remove(); }
  }
  window.NexusMuse = { create: (wrap) => new MuseAvatar(wrap) };

  /* desde la pestaña AGENTES: miniatura del avatar de cada agente y abrir el suyo para cambiarlo */
  window.NexusAvatares = {
    async miniaturas() {
      const d = await api("/api/avatares-animados"); S.d = d;
      for (const ag of d.agentes) {
        const a = porId(ag.avatar), im = $(`img[data-agav="${CSS.escape(ag.id)}"]`);
        if (im && a && mini(a)) im.src = mini(a);
      }
    },
    async agente(id) {
      UI().go("avatares");
      await cargar();
      const ag = S.d.agentes.find((x) => x.id === id);
      if (ag) abrir(ag.avatar);
    },
  };

  /* ------------------------------------------------------------ registro */
  function registrar() {
    const L = UI() && UI().loaders;
    if (!L) return setTimeout(registrar, 200);
    L.avatares = cargar;
    const on = (sel, fn) => { const el = $(sel); if (el) el.onclick = guard(fn); };
    on("#avm-crear", crear);
    on("#avm-c-ok", crearOk);
    on("#avm-c-cancel", () => $("#avm-crear-dialog").close());
    on("#avm-d-close", () => $("#avm-dialog").close());
    on("#avm-importar", () => $("#avm-file").click());
    on("#avm-mini-zip", () => { location.href = "/api/avatares-animados/miniaturas.zip?agentes=1"; });
    on("#avm-mini-hoja", () => window.open("/api/avatares-animados/hoja.png?agentes=1", "_blank"));
    $("#avm-file").onchange = guard(async () => { await importar([...$("#avm-file").files]); $("#avm-file").value = ""; });
    $("#avm-ia").onchange = guard(async () => { pintar(await api("/api/avatares-animados/asignar", { body: { avatar: $("#avm-ia").value, quien: "ia" } })); toast("Avatar de la IA cambiado"); });
    $("#avm-yo").onchange = guard(async () => { pintar(await api("/api/avatares-animados/asignar", { body: { avatar: $("#avm-yo").value, quien: "yo" } })); refrescarEscenas(); toast("Tu personaje cambiado"); });
    on("#avm-usar-chat", async () => {
      await api("/api/config", { method: "PUT", body: { "user.avatar_style": "muse", "user.avatar_enabled": true } });
      if (UI().reloadConfig) await UI().reloadConfig();
      toast("El chat muestra ahora el avatar animado del agente que contesta");
    });
    if (UI().view && UI().view() === "avatares") cargar();
  }
  registrar();
})();
