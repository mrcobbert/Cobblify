/**
 * The accounts as home shows them: launch-choices.js holds what the backend said, here each one gets a face, and the
 * keyboard steps through them. A launch locks them.
 */

/** The front of the head, with the hat layer over it, out of a skin: 8 x 8, as the game's Tab list draws it. */
export function drawFace(doc, img) {
  const canvas = doc.createElement("canvas");
  canvas.width = canvas.height = 8;
  const g = canvas.getContext("2d", { willReadFrequently: true });
  g.imageSmoothingEnabled = false;
  g.fillRect(0, 0, 8, 8); // the game takes the head's own pixels as solid, whatever the picture says
  g.drawImage(img, 8, 8, 8, 8, 0, 0, 8, 8);
  // An old 64 x 32 skin with a solid hat area has no hat: so does the game read it.
  const old = img.naturalHeight < 64;
  const hat = doc.createElement("canvas");
  hat.width = 32;
  hat.height = 16;
  const h = hat.getContext("2d", { willReadFrequently: true });
  h.drawImage(img, 32, 0, 32, 16, 0, 0, 32, 16);
  if (!old || h.getImageData(0, 0, 32, 16).data.some((v, i) => i % 4 === 3 && v < 128)) g.drawImage(hat, 8, 8, 8, 8, 0, 0, 8, 8);
  return canvas.toDataURL();
}

export function createAccounts(doc, { pick, onChange }) {
  const Img = doc.defaultView.Image;
  /** skin -> its face as a data URL, or null while there is none (being drawn, or not a skin) */
  const faces = new Map();
  let list = [], me = null, state = null, locked = false;

  function faceOf(skin) {
    if (!skin) return null;
    if (faces.has(skin)) return faces.get(skin);
    faces.set(skin, null);
    const img = new Img();
    img.onload = () => {
      try {
        if (img.naturalWidth === 64 && (img.naturalHeight === 64 || img.naturalHeight === 32)) faces.set(skin, drawFace(doc, img));
      } catch { /* the grey tile stays */ }
      if (faces.get(skin)) { dress(); onChange(); }
    };
    img.src = "data:image/png;base64," + skin;
    return null;
  }
  function dress() {
    list = list.map((a) => ({ ...a, face: faceOf(a.skin) }));
    me = me && list.find((a) => a.id === me.id);
  }

  const api = {
    get accounts() { return list; },
    /** The account a launch plays as, or null. */
    get me() { return me; },
    get locked() { return locked; },
    /** `people`: the reply of the `accounts` command, or null before the first one. */
    set(people) {
      if (people === state) return;
      state = people;
      list = people?.accounts ?? [];
      me = list.find((a) => a.id === people?.me) ?? null;
      for (const skin of faces.keys()) if (!list.some((a) => a.skin === skin)) faces.delete(skin);
      dress();
    },
    lock(on) { locked = !!on; },
    pick(id) { if (!locked && id !== me?.id && list.some((a) => a.id === id)) pick(id); },
    /** The next one or the one before, wrapping round. */
    step(d) {
      if (!list.length) return;
      const i = me ? list.indexOf(me) : d > 0 ? -1 : 0;
      api.pick(list[(i + d + list.length) % list.length].id);
    },
  };
  return api;
}
