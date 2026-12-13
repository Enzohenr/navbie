// Script del TFT de Hola KTM (modo desarrollo). Se edita en vivo: la app lo
// relee cada ~15 s. Debe definir render(nav, phone). parse(raw, nav) es opcional.
//
// nav:   { icon, dist, unit, road, eta, remaining, minutes, rerouting, raw: [textos de Maps] }
// phone: { battery, net, signal (0-4), time, intercom (% o null) }
//
// render devuelve los campos del TFT (texto vacío = oculto):
//   TurnIcon, TurnDist, TurnDistUnit, TurnRoad, ETA, Dist2Target, TurnInfo, GpsIcon (true/false)

// Ajusta lo que entendió la app antes de dibujar.
function parse(raw, nav) {
  var all = raw.join(" ").toLowerCase();
  // "Iniciando navegación…": aún no hay indicación
  if (all.indexOf("iniciando") >= 0) {
    nav.icon = "START"; nav.road = "Iniciando ruta"; nav.dist = null; nav.unit = null;
    return nav;
  }
  // "Llegando | a Plaza Central": bandera de llegada + destino
  if (all.indexOf("llegando") >= 0 || all.indexOf("has llegado") >= 0 || all.indexOf("arriving") >= 0) {
    nav.icon = "END"; nav.dist = null; nav.unit = null;
    var dest = raw.join(" | ").replace(/^.*?(llegando|has llegado|arriving)\s*\|?\s*/i, "").replace(/^(a|al|to)\s+/i, "");
    nav.road = dest || "Destino";
    nav.eta = null;
    return nav;
  }
  // Maps en español puede decir "Recalculando…" o "Volviendo a calcular la ruta"
  if (all.indexOf("calcul") >= 0 || all.indexOf("rerout") >= 0 || all.indexOf("nueva ruta") >= 0) {
    nav.rerouting = true;
  }
  return nav;
}

function render(nav, phone) {
  if (nav.rerouting) {
    return {
      TurnIcon: "UNDEFINED",          // flecha punteada: "sin indicación"
      TurnDist: "", TurnDistUnit: "",
      TurnInfo: "RUTA",               // letra grande al centro
      TurnRoad: "Recalculando...",
      ETA: phone.battery != null ? phone.battery + "%" : "",
      Dist2Target: phone.signal === 0 ? "sin señal" : (phone.net || ""),
      GpsIcon: true
    };
  }
  var road = nav.road ? (nav.road.length > 18 ? nav.road.substring(0, 17).trim() + "." : nav.road) : "";
  // Tu Google Maps solo manda "Llegada: 14:03": los minutos los calculamos
  // con la hora actual del celular.
  var left = nav.minutes;
  if (left == null && nav.eta && phone.time) {
    var a = nav.eta.split(":"), b = phone.time.split(":");
    left = (a[0] * 60 + a[1] * 1) - (b[0] * 60 + b[1] * 1);
    if (left < 0) left += 24 * 60; // llegada pasada la medianoche
  }
  var mins = "";
  if (left === 0) {
    mins = "(ya)";
  } else if (left != null) {
    // Sin espacios internos, para que el TFT no lo corte a la mitad
    var mm = left % 60;
    mins = left >= 60
      ? "(" + Math.floor(left / 60) + "h" + (mm < 10 ? "0" : "") + mm + ")"
      : "(" + left + "min)";
  }
  return {
    TurnIcon: nav.icon,
    TurnDist: nav.dist,
    TurnDistUnit: nav.unit,
    TurnRoad: [road, nav.eta, mins].filter(function (x) { return x; }).join(" "),
    // Arriba: intercomunicador (si Android lo conoce). Abajo: celular y red, "72% 4G"
    ETA: phone.intercom != null ? (phone.intercom >= 100 ? "I100%" : "I " + phone.intercom + "%") : "",
    Dist2Target: [phone.battery != null ? phone.battery + "%" : "", phone.signal === 0 ? "sin señal" : (phone.net || "")]
      .filter(function (x) { return x; }).join(" "),
    TurnInfo: nav.rerouting ? "RUTA" : "",
    GpsIcon: true
  };
}
