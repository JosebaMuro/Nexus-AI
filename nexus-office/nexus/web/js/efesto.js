/* Agente IA — Efesto (la última versión del proyecto Herrero) dentro de la pestaña HERRERO. Usa window.NexusUI y
   /api/herrero/efesto/... (nexus/efesto.py arranca el motor nativo de Efesto en 127.0.0.1). Sin Efesto en el paquete
   la pestaña sigue con el motor clásico (herrero.js). */
(() => {
  "use strict";
  const $ = (s, r = document) => r.querySelector(s);
  const $$ = (s, r = document) => [...r.querySelectorAll(s)];
  const UI = () => window.NexusUI;
  const esc = (s) => UI().esc(s);
  const api = (...a) => UI().api(...a);
  const toast = (...a) => UI().toast(...a);
  const guard = (fn) => UI().guard(fn);
  const on = (sel, fn) => { const el = $(sel); if (el) el.onclick = guard(fn); };
  const num = (v, d = 1) => (v === null || v === undefined || Number.isNaN(+v) ? "—" : (+v).toLocaleString("es-ES", { maximumFractionDigits: d }));
  const eur = (v) => (v === null || v === undefined ? "—" : (+v).toLocaleString("es-ES", { style: "currency", currency: "EUR" }));
  const E = { estado: null, ficha: null, res: null, tab: "resumen", usar: localStorage.getItem("efesto.usar") !== "0" };
  const EJEMPLOS = [
    ["Nave 30×15", "Nave a dos aguas de 30 x 15 m, 6 m al alero, panel sándwich, en Vitoria"],
    ["Marquesina 3 coches", "Marquesina para 3 coches en Burgos, galvanizada, chapa grecada"],
    ["Entreplanta 8×5", "Entreplanta de 8 x 5 m a 3 m de altura para almacén con rejilla tramex"],
    ["Escalera", "Escalera recta de 3 m de altura y 1 m de ancho con barandilla, pintada"],
    ["Barandilla inox", "Barandilla de 12 m de acero inoxidable con cables"],
    ["Cubierta de cerchas", "Cubierta de cerchas de 18 m de luz y 30 m de largo en Zaragoza"],
    ["Cancela", "Cancela corredera de 5 m de ancho y 2 m de alto lacada en negro"],
    ["Rack", "Estantería de carga de 10 m con 4 niveles para palés de 1000 kg"],
    ["Pórtico polipasto", "Pórtico de elevación de 6 m de luz y 4 m de alto para polipasto de 2 t"],
  ];
  const TABS = [["resumen", "Resumen"], ["comprobaciones", "Cálculo"], ["despiece", "Despiece"], ["corte", "Corte"],
    ["chapas", "Chapas y tornillería"], ["soldaduras", "Soldadura"], ["montaje", "Montaje"], ["presupuesto", "Presupuesto"],
    ["normativa", "Normativa"], ["ficheros", "Ficheros"]];

  const tabla = (cab, filas) => `<div style="overflow-x:auto"><table class="tbl"><tr>${cab.map((c) => `<th>${esc(c)}</th>`).join("")}</tr>${filas.map((f) => `<tr>${f.map((c) => `<td>${c}</td>`).join("")}</tr>`).join("")}</table></div>`;
  const barra = (u) => {
    const p = Math.round(u * 100), cls = u > 1 ? "bad" : u > 0.9 ? "warn" : "ok";
    return `<div style="display:flex;align-items:center;gap:6px"><div style="flex:1;min-width:60px;height:6px;border-radius:3px;background:var(--line)"><div style="width:${Math.min(100, p)}%;height:100%;border-radius:3px;background:var(--${cls})"></div></div><span class="mono">${p} %</span></div>`;
  };

  function aplicarModo() {
    const sinClasico = !!window.__hrSinClasico;
    const hay = !!(E.estado && E.estado.instalado && !E.estado.error), activo = hay && (E.usar || sinClasico);
    $("#ef-motor").style.display = E.estado && E.estado.instalado ? "" : "none";
    $("#ef-vista").style.display = activo ? "" : "none";
    $("#ef-proyectos-panel").style.display = activo ? "" : "none";
    $("#ef-catalogo-panel").style.display = activo ? "" : "none";
    $("#hr-clasico").style.display = activo || sinClasico ? "none" : "";
    $("#hr-res").style.display = activo || sinClasico ? "none" : "";
    if ($("#ef-usar")) $("#ef-usar").closest("label").style.display = sinClasico ? "none" : "";
  }

  async function cargar() {
    if (!$("#ef-motor")) return;
    try { E.estado = await api("/api/herrero/efesto"); } catch (e) { E.estado = { instalado: false, error: String(e.message || e) }; }
    const st = E.estado;
    if (st.instalado) {
      const srv = st.servidor || {};
      $("#ef-tag").className = "tag " + (st.error ? "bad" : "ok");
      $("#ef-info").textContent = st.error ? `Efesto no arranca: ${st.error}. Se usa el motor clásico.`
        : `Efesto ${st.version || ""} · motor nativo de la app Efesto · IA: ${(srv.ia && srv.ia.endpoint) || "reglas y diccionario"} · datos: ${st.datos || ""}`;
      $("#ef-usar").checked = E.usar;
      $("#ef-app").style.display = st.app && ["127.0.0.1", "localhost", "[::1]"].includes(location.hostname) ? "" : "none";
      $("#ef-ia-nota").textContent = srv.ia && /desactivado/.test(srv.ia.endpoint || "") ? "(sin endpoint: pon la clave de FreeLLMAPI en Ajustes)" : "";
      if (!$("#ef-ejemplos").childElementCount) {
        $("#ef-ejemplos").innerHTML = '<span class="muted">Ejemplos:</span>' + EJEMPLOS.map(([t, e]) => `<button class="chip" data-efej="${esc(e)}" title="${esc(e)}">${esc(t)}</button>`).join("");
        $$("[data-efej]").forEach((b) => (b.onclick = () => { $("#ef-texto").value = b.dataset.efej; $("#ef-texto").focus(); }));
      }
      if (!st.error) proyectos().catch(() => {});
    }
    aplicarModo();
  }

  /* ---------------------------------------------------------------- ficha «lo que he entendido» */
  function campoEditable(ed, valor) {
    const id = `ef-c-${ed.campo}`;
    if (ed.tipo === "opcion") return `<select class="input" id="${id}" data-campo="${esc(ed.campo)}" style="width:auto"><option value="">(${esc(valor || "sin cambiar")})</option>${ed.opciones.map((o) => `<option>${esc(o)}</option>`).join("")}</select>`;
    return `<input class="input" id="${id}" data-campo="${esc(ed.campo)}" ${ed.tipo === "numero" ? 'type="number" step="0.01"' : ""} placeholder="${esc(valor || "")}" style="width:${ed.tipo === "numero" ? 110 : 200}px">`;
  }
  function verFicha(f) {
    E.ficha = f;
    const vals = Object.fromEntries(f.ficha.map((r) => [r.campo, r.valor]));
    $("#ef-ficha").innerHTML = `<div class="panel col"><h3>Lo que he entendido <span class="sub">${esc(f.tipologia_texto)} · ${esc(f.tipologia_origen)}${f.alternativas.length ? " · también podría ser: " + esc(f.alternativas.join(", ")) : ""}</span></h3>
      ${tabla(["Dato", "Valor", "De dónde sale"], f.ficha.map((r) => [esc(r.etiqueta), `<b>${esc(r.valor)}</b>`, `<span class="muted">${esc(r.origen)}</span>`]))}
      ${(f.notas || []).map((n) => `<div class="muted">· ${esc(n)}</div>`).join("")}${(f.ia || []).map((n) => `<div class="muted">· ${esc(n)}</div>`).join("")}
      <details><summary class="muted" style="cursor:pointer">Corregir datos de la ficha</summary>
        <div class="row" style="margin-top:8px"><label class="row" style="gap:6px">Tipología <select class="input" id="ef-tipo" style="width:auto">${f.tipologias.map((t) => `<option value="${esc(t.id)}" ${t.id === f.tipologia ? "selected" : ""}>${esc(t.texto)}</option>`).join("")}</select></label>
        ${f.editables.map((ed) => `<label class="row" style="gap:6px">${esc(ed.etiqueta)} ${campoEditable(ed, vals[ed.campo])}</label>`).join("")}</div></details>
      <div class="row"><button class="btn primary" id="ef-recalcular" style="margin-left:auto">${f.resultado ? "RECALCULAR" : "CALCULAR CON ESTA FICHA"}</button></div></div>`;
    on("#ef-recalcular", () => calcular(true));
  }
  function cambios() {
    const c = {};
    $$("[data-campo]", $("#ef-ficha")).forEach((el) => { if (el.value !== "") c[el.dataset.campo] = el.type === "number" ? +el.value : el.value; });
    return c;
  }

  async function entender() {
    const texto = $("#ef-texto").value.trim();
    if (!texto) return toast("Describe la estructura", true);
    $("#ef-ficha").innerHTML = '<div class="panel"><span class="spin"></span> Efesto está leyendo la petición…</div>';
    $("#ef-res").innerHTML = "";
    verFicha(await api("/api/herrero/efesto/entender", { body: { texto, ia: $("#ef-ia").checked } }));
  }
  async function calcular(conFicha = false) {
    const body = { ia: $("#ef-ia").checked };
    if (conFicha && E.ficha) { body.id = E.ficha.id; body.cambios = cambios(); const t = $("#ef-tipo"); if (t && t.value !== E.ficha.tipologia) body.tipologia = t.value; }
    else { body.texto = $("#ef-texto").value.trim(); if (!body.texto) return toast("Describe la estructura", true); }
    $("#ef-res").innerHTML = '<div class="panel"><span class="spin"></span> Efesto está calculando, despiezando y dibujando…</div>';
    const r = await api("/api/herrero/efesto/calcular", { body });
    verFicha(r); mostrar(r);
  }

  /* ---------------------------------------------------------------- resultado */
  function mostrar(r) {
    E.res = r;
    const s = r.resultado.resumen, fich = Object.fromEntries(r.ficheros.map((f) => [f.nombre, f.url]));
    const ok = r.resultado.comprobaciones.every((c) => c.ok);
    $("#ef-res").innerHTML = `
      <div class="panel col"><h3>${esc(s.tipologia)} <span class="sub">${esc(s.medidas)} · ${esc(s.acero)} · ${esc(s.acabado)}${s.cubierta ? " · " + esc(s.cubierta) : ""} · ${ok ? '<span class="tag ok">cumple</span>' : '<span class="tag bad">revisar</span>'}</span></h3>
        <div class="grid g4">${[["Acero", num(s.acero_kg, 0) + " kg"], ["Ratio", esc(s.ratio)], ["Aprovechamiento máx.", num(100 * (s.eta_max || 0), 0) + " %"], ["Soldadura", num(s.soldadura_m) + " m"]]
          .map(([k, v]) => `<div class="panel stat"><span class="k">${k}</span><span class="v">${v}</span></div>`).join("")}</div>
        <div class="row" style="margin-top:8px"><a class="btn primary" href="${esc(fich["proyecto.pdf"])}" target="_blank" rel="noopener">PROYECTO PDF</a>
          <a class="btn" href="${esc(fich["planos-a3.pdf"])}" target="_blank" rel="noopener">PLANOS A3</a><a class="btn" href="${esc(fich["planos.dxf"])}" download>DXF</a>
          <a class="btn" href="${esc(fich["modelo.dae"])}" download title="SketchUp 2017: Archivo > Importar">SKETCHUP</a><a class="btn" href="${esc(fich["despiece.csv"])}" download>DESPIECE CSV</a>
          <button class="btn" id="ef-guardar-ver">GUARDAR PROYECTO</button><button class="btn" id="ef-al-chat">EXPLICAR CON EL AGENTE</button></div>
        <div class="row" id="ef-guardar" style="display:none;margin-top:6px"><input class="input" id="ef-g-nombre" placeholder="Nombre" value="${esc((r.proyecto && r.proyecto.nombre) || "")}" style="flex:1 1 160px;min-width:0">
          <input class="input" id="ef-g-cliente" placeholder="Cliente" value="${esc((r.proyecto && r.proyecto.cliente) || "")}" style="flex:1 1 160px;min-width:0"><input class="input" id="ef-g-obra" placeholder="Obra" value="${esc((r.proyecto && r.proyecto.obra) || "")}" style="flex:1 1 160px;min-width:0">
          <button class="btn primary" id="ef-g-ok">GUARDAR</button></div>
      </div>
      <div class="grid g2" style="margin-top:16px">
        <div class="panel col"><h3>Render 3D <span class="sub">z-buffer y sombras</span></h3><img src="${esc(fich["render.png"])}" alt="Render de la estructura" style="width:100%;border-radius:8px;cursor:zoom-in" data-zoom loading="lazy"></div>
        <div class="panel col"><h3>Isométrica <span class="sub">marcas del despiece</span></h3><img src="${esc(fich["isometrica.svg"])}" alt="Isométrica" style="width:100%;background:#fff;border-radius:8px;cursor:zoom-in" data-zoom loading="lazy"></div>
      </div>
      <div class="panel col" style="margin-top:16px"><div class="row" id="ef-tabs">${TABS.map(([k, t]) => `<button class="chip${k === E.tab ? " on" : ""}" data-eftab="${k}">${esc(t)}</button>`).join("")}</div><div id="ef-tab"></div></div>`;
    $$("[data-zoom]", $("#ef-res")).forEach((im) => (im.onclick = () => { const d = document.createElement("div"); d.className = "lightbox"; d.innerHTML = `<img src="${im.src}" style="background:#fff">`; d.onclick = () => d.remove(); document.body.appendChild(d); }));
    $$("[data-eftab]").forEach((b) => (b.onclick = () => { E.tab = b.dataset.eftab; $$("[data-eftab]").forEach((x) => x.classList.toggle("on", x === b)); pestana(); }));
    on("#ef-guardar-ver", () => { $("#ef-guardar").style.display = ""; $("#ef-g-nombre").focus(); });
    on("#ef-g-ok", async () => {
      const g = await api("/api/herrero/efesto/proyectos", { body: { id: r.id, nombre: $("#ef-g-nombre").value, cliente: $("#ef-g-cliente").value, obra: $("#ef-g-obra").value } });
      toast(`Proyecto «${g.nombre}» guardado`); $("#ef-guardar").style.display = "none"; proyectos();
    });
    on("#ef-al-chat", () => {
      const p = $("#hr-pregunta"); if (!p) return;
      p.value = `Explícame este proyecto de Efesto (${s.tipologia}, ${s.medidas}, ${s.acero}): ${r.resultado.comprobaciones.map((c) => `${c.elemento} ${c.descripcion} ${Math.round(c.eta * 100)} %`).join("; ")}. Peso ${Math.round(s.acero_kg)} kg. Avisos: ${(r.resultado.avisos || []).join(" ")} ¿Qué debo vigilar al fabricarlo y montarlo?`;
      $("#hr-preguntar").click();
    });
    pestana();
  }

  function pestana() {
    const r = E.res.resultado, el = $("#ef-tab"), p = r.presupuesto;
    const vista = {
      resumen: () => {
        const s = r.resumen;
        return tabla(["Dato", "Valor"], [["Perfiles", num(s.perfiles_kg, 0) + " kg"], ["Chapas", num(s.chapas_kg, 0) + " kg"], ["Pintura / galvanizado", num(s.pintura_m2) + " m²"],
          ["Consumible de soldadura", num(s.consumible_kg) + " kg"], ["Nieve", num(s.nieve, 2) + " kN/m²"], ["Viento", num(s.viento, 2) + " kN/m²"], ["Presupuesto", eur(p.total) + (p.sin_precio ? ` · ${p.sin_precio} partidas sin precio` : "")]].map(([a, b]) => [esc(a), b]))
          + (r.avisos || []).map((a) => `<div class="tag warn" style="white-space:normal;margin:2px 0">${esc(a)}</div>`).join("");
      },
      comprobaciones: () => tabla(["Elemento", "Comprobación", "Aprovechamiento", "Detalle"], r.comprobaciones.map((c) => [esc(c.elemento), esc(c.descripcion), barra(c.eta), `<span class="muted">${esc(c.detalle || "")}</span>`])),
      despiece: () => tabla(["Marca", "Pieza", "Perfil", "Longitud", "Ud", "Corte", "kg"], r.despiece.map((d) => [`<b>${esc(d.marca)}</b>`, esc(d.descripcion), esc(d.perfil), `${num(d.longitud_mm, 0)} mm`, d.ud, esc(d.corte || ""), num(d.kg, 1)])),
      corte: () => `<pre class="mono" style="white-space:pre-wrap;font-size:12px">${esc((r.corte || []).join("\n"))}</pre>`,
      chapas: () => tabla(["Marca", "Ud", "Medidas (mm)", "kg", "Chapa"], r.chapas.map((c) => [`<b>${esc(c.marca)}</b>`, c.ud, esc(c.medidas), num(c.kg, 1), esc(c.descripcion)]))
        + tabla(["Ud", "Tornillería", "Especificación", "Uso"], r.tornilleria.map((t) => [t.ud, esc(t.descripcion), esc(t.especificacion), esc(t.uso)])),
      soldaduras: () => tabla(["Unión", "Tipo", "Garganta", "Uniones", "mm/unión", "Total", "Consumible", "Proceso", "Posición"], r.soldaduras.map((w) => [esc(w.union), esc(w.tipo), `a = ${num(w.garganta_mm)} mm`, w.uniones, num(w.longitud_mm, 0), `${num(w.total_m, 2)} m`, `${num(w.consumible_kg, 2)} kg`, esc(w.proceso), esc(w.posicion)])),
      montaje: () => `<ol>${(r.montaje || []).map((m) => `<li>${esc(m)}</li>`).join("")}</ol>`,
      presupuesto: () => tabla(["Apartado", "Concepto", "Cantidad", "Precio", "Total", "Nota"], p.lineas.map((l) => [esc(l.apartado), esc(l.concepto), `${num(l.cantidad, 2)} ${esc(l.unidad.replace(/^€\//, ""))}`, l.precio == null ? '<span class="tag warn">sin precio</span>' : `${num(l.precio, 2)} ${esc(l.unidad)}`, eur(l.total), `<span class="muted">${esc(l.nota || "")}</span>`]))
        + `<div class="row" style="margin-top:6px"><b>Coste directo ${eur(p.directo)} · margen ${eur(p.margen)} · base ${eur(p.base)} · IVA ${eur(p.iva)} · total ${eur(p.total)}</b></div>`
        + (p.sin_precio ? `<div class="muted">Las partidas sin precio no suman. Los precios salen de la base de precios de Efesto (facturas, tarifas, distribuidores cercanos y precios a mano): ${E.estado && E.estado.app ? "ábrela con ABRIR EFESTO COMPLETO › Precios" : "se rellena en la app de Efesto"}; la pestaña y la app comparten la misma base.</div>` : ""),
      normativa: () => (r.normativa || []).map((n) => `<div style="margin:6px 0"><b>${esc(n.codigo)}</b> · ${esc(n.titulo)}<div class="muted">${esc(n.resumen)}</div></div>`).join(""),
      ficheros: () => `<div class="row">${E.res.ficheros.map((f) => `<a class="btn sm" href="${esc(f.url)}" target="_blank" rel="noopener">${esc(f.etiqueta)}</a>`).join("")}</div>
        <div class="muted" style="margin-top:6px">Los apartados salen por separado, cada uno con su destinatario y su numeración (taller, soldador, montador, cliente…).</div>`,
    };
    el.innerHTML = (vista[E.tab] || vista.resumen)();
  }

  /* ---------------------------------------------------------------- proyectos y prontuario */
  async function proyectos() {
    const r = await api("/api/herrero/efesto/proyectos");
    $("#ef-proyectos").innerHTML = r.proyectos.length ? tabla(["Nombre", "Cliente", "Estructura", "kg", "Presupuesto", "Estado", "Actualizado", ""], r.proyectos.map((p) => [
      `<b>${esc(p.nombre)}</b>`, esc(p.cliente || ""), esc(`${p.tipo} ${p.medidas}`), num(p.kg, 0), p.presupuesto == null ? "—" : eur(p.presupuesto), esc(p.estado),
      `<span class="mono muted">${esc(new Date(p.actualizado).toLocaleString("es-ES"))}</span>`,
      `<button class="btn sm" data-efabrir="${esc(p.id)}">ABRIR</button> <button class="btn sm danger admin-only" data-efborrar="${esc(p.id)}">✕</button>`]))
      : '<p class="muted">Sin proyectos guardados. Calcula uno y pulsa GUARDAR PROYECTO (los de la app de Efesto salen aquí también).</p>';
    $$("[data-efabrir]").forEach((b) => (b.onclick = guard(async () => {
      const r2 = await api(`/api/herrero/efesto/proyectos/${encodeURIComponent(b.dataset.efabrir)}`);
      $("#ef-texto").value = r2.texto || ""; verFicha(r2); mostrar(r2); $("#ef-ficha").scrollIntoView({ behavior: "smooth" });
    })));
    $$("[data-efborrar]").forEach((b) => (b.onclick = guard(async () => {
      if (!confirm("¿Borrar el proyecto de Efesto? También desaparece de la app de Efesto.")) return;
      await api(`/api/herrero/efesto/proyectos/${encodeURIComponent(b.dataset.efborrar)}`, { method: "DELETE" }); toast("Proyecto borrado"); proyectos();
    })));
  }
  async function catalogo() {
    const r = await api(`/api/herrero/efesto/catalogo?q=${encodeURIComponent($("#ef-q").value)}`);
    $("#ef-cat").innerHTML = r.series.map((s) => `<h4>${esc(s.serie)} <span class="muted">${s.total} perfiles</span></h4>` + tabla(["Perfil", "kg/m", "A cm²", "Iy cm⁴", "Iz cm⁴", "Wpl cm³"],
      s.perfiles.map((p) => [esc(p.nombre), num(p.kgm, 2), num(p.area, 1), num(p.iy, 1), num(p.iz, 1), num(p.wpl, 1)]))).join("") || '<p class="muted">Ningún perfil se llama así.</p>';
  }

  on("#ef-entender", entender);
  on("#ef-calcular", () => calcular(false));
  on("#ef-buscar", catalogo);
  on("#ef-app", async () => { await api("/api/herrero/efesto/abrir-app", { method: "POST" }); toast("Abriendo Efesto en el escritorio…"); });
  if ($("#ef-q")) $("#ef-q").onkeydown = (e) => { if (e.key === "Enter") $("#ef-buscar").click(); };
  if ($("#ef-texto")) $("#ef-texto").onkeydown = (e) => { if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) $("#ef-calcular").click(); };
  if ($("#ef-usar")) $("#ef-usar").onchange = () => { E.usar = $("#ef-usar").checked; localStorage.setItem("efesto.usar", E.usar ? "1" : "0"); aplicarModo(); };

  function registrar() {
    const L = UI() && UI().loaders;
    if (!L || !L.herrero) return setTimeout(registrar, 250);
    if (L.herrero.__efesto) return;
    const previo = L.herrero;
    L.herrero = async (...a) => { cargar().catch(() => {}); return previo(...a); };
    L.herrero.__efesto = true;
    if (UI().view && UI().view() === "herrero") cargar().catch(() => {});
  }
  registrar();
})();
