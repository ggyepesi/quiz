// Base URL of the Java ViewableHttpServer.
// Default: same origin ('') — calls go to /api/... and the Vite dev server
// proxies them to localhost:7070 (see vite.config.js). This way the API and
// images travel through whatever serves the page (localhost, LAN IP, or a
// single ngrok tunnel) with no CORS and no second port to expose.
// Override with VITE_API only if the API is reached directly elsewhere.
function apiBase() {
  return import.meta.env.VITE_API ?? '';
}

/** Resolve a server-relative path (e.g. an image URL) against the API base.
 *  Absolute URLs (e.g. a Wikimedia Commons chart) are returned untouched. */
export function assetUrl(path) {
  if (/^(https?:\/\/|data:image\/)/.test(path)) return path;
  return `${apiBase()}${path}`;
}

async function json(url, onMissing) {
  const r = await fetch(url, {
    cache: 'no-store',
    headers: { 'ngrok-skip-browser-warning': '1' }
  });
  if (r.status === 404) onMissing?.();
  if (!r.ok) return null;
  return r.json();
}

/**
 * The part of a served address a reader should see. An address is `domain:Type` —
 * a bare type name stopped identifying one collection once domains began sharing
 * models, so the domain travels with it — but the domain is already the heading it
 * is listed under, so showing it again just makes the name longer.
 * @param {string} address
 * @returns {string}
 */
export function typeLabel(address) {
  if (!address) return '';
  const mark = address.lastIndexOf(':');
  return mark > 0 ? address.slice(mark + 1) : address;
}

/** @returns {Promise<string[]>} registered type names */
export function getTypes() {
  return json(`${apiBase()}/api/types`);
}

/**
 * Types grouped by domain: [{ name, types: [...] }]. Falls back to a single
 * "All" group on an older server that lacks /api/domains.
 * @returns {Promise<Array<{name:string,types:string[]}>>}
 */
export async function getDomains() {
  try {
    const d = await json(`${apiBase()}/api/domains`);
    if (Array.isArray(d) && d.length) return d;
  } catch (_) {
    /* fall through to flat list */
  }
  const types = (await getTypes()) ?? [];
  return types.length ? [{ name: 'All', types }] : [];
}

/** @returns {Promise<Array<{id:string,name:string,type:string}>>} shallow list.
 *  With `group` (a dimension bucket fullName), returns only that bucket's members. */
export function getList(type, group = '') {
  const p = new URLSearchParams({ type });
  if (group) p.set('group', group);
  return json(`${apiBase()}/api/viewables?${p}`);
}

/** The declared groupable dimensions for a type: [{ label, path, kind }]. */
export function getDimensions(type) {
  return json(`${apiBase()}/api/dimensions?type=${encodeURIComponent(type)}`);
}

/** Per-field coverage + verdict for a type: [{ label, path, present, total,
 *  expectation, verdict }] — the data-quality report. */
export function getCoverage(type) {
  return json(`${apiBase()}/api/coverage?type=${encodeURIComponent(type)}`);
}

export function viewableHref({ type, id }) {
  return `/?${new URLSearchParams({ type, id })}`;
}

/** A card, or — with `via` from a collection member's chip — that member as its
 *  collection's config projects it ({type, id} of the owning card, config `path`).
 *  @returns {Promise<object|null>} full ViewableView */
export function getViewable(type, id, via = null, onMissing) {
  const base = `${apiBase()}/api/viewable/${encodeURIComponent(type)}/${encodeURIComponent(id)}`;
  if (!via) return json(base, onMissing);
  const p = new URLSearchParams({ root: via.type, rootId: via.id, path: via.path });
  return json(`${base}?${p}`, onMissing);
}

export function getMap({ type, id }, options = {}, onMissing) {
  return json(`${apiBase()}/api/map/${encodeURIComponent(id)}?${new URLSearchParams({ type, ...options })}`, onMissing);
}

/** Fields of a type, or — with a dotted `path` — the fields available under a
 *  reference (e.g. path="namedAfter" → the target's fields), for deep config.
 *  @returns {Promise<Array<{name:string,label:string,kind:string,expandable:boolean}>>} */
export function getFields(type, path = '') {
  const p = new URLSearchParams({ type });
  if (path) p.set('path', path);
  return json(`${apiBase()}/api/fields?${p}`);
}

/** @returns {Promise<object|null>} the group tree, or null if the type has none */
export function getGroups(type) {
  return json(`${apiBase()}/api/groups?type=${encodeURIComponent(type)}`);
}

/** A stateless ordered-card deck. `order` is the comparable field path;
 *  prompt and answer are independent ViewConfig field selections. */
export function getOrderingQuiz(
  type,
  {
    prompt = 'name',
    answer = '',
    order,
    valueType = 'DATE',
    direction = 'ASCENDING',
    equalValues = 'EQUIVALENT',
    n = 10,
    group = ''
  }
) {
  const p = new URLSearchParams({
    type, prompt, answer, order, valueType, direction, equalValues, n: String(n)
  });
  if (group) p.set('group', group);
  return json(`${apiBase()}/api/ordering?${p}`);
}

// Saved quiz definitions and generated play data.
async function quizRequest(path, options = {}) {
  const response = await fetch(`${apiBase()}${path}`, { cache: 'no-store', ...options,
    headers: { 'ngrok-skip-browser-warning': '1', ...options.headers } });
  const result = await response.json().catch(() => null);
  if (!response.ok || result === null) {
    const error = new Error(response.status === 401 ? 'Check the editor username and password.'
      : result?.error ?? 'Could not reach the quiz service.');
    error.status = response.status;
    throw error;
  }
  return result;
}

export const getQuizSetup = () => quizRequest('/api/quiz-setup');
export const getSavedQuizzes = () => quizRequest('/api/saved-quizzes');
export const playSavedQuiz = (domain, name) =>
  quizRequest(`/api/saved-quizzes/play?${new URLSearchParams({ domain, name })}`);
export const getBlindMap = (url, signal) => quizRequest(url, { signal });
// Questions of one quiz that share a map frame name the same background layer; fetch it once.
const blindMapLayers = new Map();
export function getBlindMapLayer(url) {
  if (!blindMapLayers.has(url)) {
    const request = quizRequest(url).catch(error => {
      if (blindMapLayers.get(url) === request) blindMapLayers.delete(url);
      throw error;
    });
    blindMapLayers.set(url, request);
    if (blindMapLayers.size > 8) blindMapLayers.delete(blindMapLayers.keys().next().value);
  }
  return blindMapLayers.get(url);
}
const postQuiz = (url, body) => quizRequest(url, {
  method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body)
});
export const tryQuiz = (definition) => postQuiz('/api/quiz-setup/try', definition);
export const nextSavedQuizNode = (domain, name, path, endNode, guess) =>
  postQuiz('/api/saved-quizzes/next-node', { domain, name, path, endNode, guess });
export const nextTrialQuizNode = (trial, path, endNode, guess) =>
  postQuiz('/api/saved-quizzes/next-node', { trial, path, endNode, guess });
const editSavedQuiz = (path, method, credentials, jsonBody) => quizRequest(path, {
  method,
  // Use the credentials from the form and let it handle any authentication error.
  credentials: 'omit',
  headers: { Authorization: `Basic ${credentials}`, ...(jsonBody && { 'Content-Type': 'application/json' }) },
  body: jsonBody && JSON.stringify(jsonBody)
});
export const saveQuiz = (definition, credentials) => editSavedQuiz('/api/quiz-setup/save', 'POST', credentials, definition);
export const deleteSavedQuiz = (domain, name, credentials) => editSavedQuiz(
  `/api/saved-quizzes/delete?${new URLSearchParams({ domain, name })}`, 'DELETE', credentials);

// --- Model builder (password-gated) -------------------------------------

/** Base64 Basic-auth credential for the builder endpoints. */
export function basicCred(user, pass) {
  return btoa(`${user}:${pass}`);
}

/** @returns {Promise<{ok:boolean, status:number, data:any}>} */
async function builderGet(path, cred, asText = false) {
  const r = await fetch(`${apiBase()}${path}`, {
    cache: 'no-store',
    headers: { Authorization: `Basic ${cred}`, 'ngrok-skip-browser-warning': '1' }
  });
  if (!r.ok) return { ok: false, status: r.status, data: null };
  return { ok: true, status: r.status, data: asText ? await r.text() : await r.json() };
}

export const getBuilderModel = (cred) => builderGet('/api/builder/model', cred);
export const getBuilderRuleTree = (cred) => builderGet('/api/builder/ruletree', cred);
export const getBuilderSparql = (cred, depth = 0) =>
  builderGet(`/api/builder/sparql?depth=${depth}`, cred, true);
