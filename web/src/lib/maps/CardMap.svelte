<script>
  import { viewableHref } from '../api.js';
  import ViewableCard from '../ViewableCard.svelte';
  import MapDrawing from './MapDrawing.svelte';
  import MapAppearance from './MapAppearance.svelte';

  let { map, extent, setExtent, appearance, setAppearance, geometryLayer, setGeometryLayer,
    viewport, setViewport, onNavigate, loading = false, fieldTab = $bindable(null) } = $props();

  const fitZoom = 100;
  const maxZoom = 300;
  const zoomStep = 25;
  const extentFrame = $derived(map.extents?.[extent]?.viewBox);
  const zoomPercent = $derived(viewport?.zoom ?? fitZoom);
  const viewBox = $derived(zoomedFrame(extentFrame, viewport));
  // Keep the labels and point readable at each extent as the SVG zooms.
  const labelScale = $derived(viewBox ? Number(viewBox.split(' ')[2]) /
    Number(map.viewBox.split(' ')[2]) : 1);

  function zoomedFrame(frame, view) {
    if (!frame || view.zoom === fitZoom) return frame;
    const [left, top, width, height] = frame.trim().split(/\s+/).map(Number);
    const visibleWidth = width * fitZoom / view.zoom;
    const visibleHeight = height * fitZoom / view.zoom;
    return [left + (width - visibleWidth) / 2 + view.x * width,
      top + (height - visibleHeight) / 2 + view.y * height,
      visibleWidth, visibleHeight].join(' ');
  }

  function moveViewport(zoom, x, y) {
    const limit = (1 - fitZoom / zoom) / 2;
    const bound = value => Math.min(limit, Math.max(-limit, value));
    setViewport({ zoom, x: bound(x), y: bound(y) });
  }

  function setZoom(zoom) {
    moveViewport(zoom, viewport.x, viewport.y);
  }

  function beginPan() {
    const { zoom, x, y } = viewport;
    const [, , width, height] = extentFrame.trim().split(/\s+/).map(Number);
    return (dx, dy) => moveViewport(zoom, x - dx / width, y - dy / height);
  }

  function follow(event, target) {
    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    if (!loading) onNavigate(target);
  }
</script>

{#snippet renderMap()}
  {#if viewBox}
    {#if Object.keys(map.extents).length > 1}
      <div class="extents" role="group" aria-label="Map extent">
        {#each Object.entries(map.extents) as [key, option]}
          <button aria-pressed={extent === key} disabled={loading}
            onclick={() => setExtent(key)}>{option.label}</button>
        {/each}
      </div>
    {/if}
    <MapAppearance options={map.appearanceOptions} {appearance} onChange={setAppearance} disabled={loading}
      geometryLayers={map.geometryLayers} {geometryLayer} onGeometryLayerChange={setGeometryLayer}
      overlayChoices={map.overlayChoices} />
    <div class="zoom" role="group" aria-label="Map zoom">
      <span>Zoom</span>
      <button aria-label="Zoom out" title="Zoom out" disabled={loading || zoomPercent <= fitZoom}
        onclick={() => setZoom(zoomPercent - zoomStep)}>−</button>
      <button aria-label="Reset zoom" title="Reset zoom" disabled={loading || zoomPercent === fitZoom}
        onclick={() => setZoom(fitZoom)}>{zoomPercent}%</button>
      <button aria-label="Zoom in" title="Zoom in" disabled={loading || zoomPercent >= maxZoom}
        onclick={() => setZoom(zoomPercent + zoomStep)}>+</button>
    </div>
    {#if loading}<p role="status">Updating map…</p>{/if}
    <div class="drawing">
      <MapDrawing {viewBox} land={map.land} background={map.background} label={map.title}
        overlay={map.overlay?.drawing} features={map.features} placeLabels={map.placeLabels} {labelScale} {onNavigate} {loading}
        beginPan={zoomPercent > fitZoom ? beginPan : null} />
    </div>
    {#if map.overlay?.source}
      <p class="sources">
        <a href={map.overlay.source.url} target="_blank" rel="noreferrer">{map.overlay.source.label}</a>
        {#if !map.overlay.drawing} · No overlay features in this extent.{/if}
      </p>
    {/if}
    {#if map.outsideFrame?.length}
      <p class="sources">Parts beyond this view include {map.outsideFrame.join(', ')}.</p>
    {/if}
  {/if}
{/snippet}

<section class="map" aria-labelledby="browse-map-title" aria-busy={loading}>
  <h2 id="browse-map-title" tabindex="-1">{map.title}</h2>
  {#if map.presentation}
    <ViewableCard view={map.presentation} bind:fieldTab {renderMap} />
  {:else}
  {@render renderMap()}
  <p class="sources">
    {#if map.source}
      {#if map.contextSource}
        <a href={map.contextSource.url} target="_blank" rel="noreferrer">{map.contextSource.label}</a>
        ·
      {/if}
      <a href={map.source.url} target="_blank" rel="noreferrer">{map.source.label}</a>
    {:else if !map.background}
      Natural Earth 1:10m · v5.1.2 · Public domain
      <a href="https://www.naturalearthdata.com/downloads/10m-cultural-vectors/10m-admin-0-details/" target="_blank" rel="noreferrer">Boundaries</a>
    {/if}
    {#each map.features.filter(feature => feature.source) as feature}
      · <a href={feature.source.url} target="_blank" rel="noreferrer">{feature.card.name} · {feature.source.label}</a>
    {/each}
    {#if map.sourceCard}
      · <a href={viewableHref(map.sourceCard)} data-map-card={viewableHref(map.sourceCard)}
        onclick={(event) => follow(event, map.sourceCard)}>Boundary record</a>
    {/if}
  </p>
  {/if}
</section>

<style>
  h2 { font-size: 1.15rem; margin: 0; }
  .extents, .zoom { display: flex; flex-wrap: wrap; align-items: center; gap: 4px; }
  .extents button, .zoom button { padding: 5px 9px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .extents button[aria-pressed="true"] { background: var(--accent-weak); color: var(--accent); border-color: var(--accent); }
  .drawing { margin-top: 12px; }
  .sources { color: var(--muted); font-size: 12px; margin: 9px 0 0; }
</style>
