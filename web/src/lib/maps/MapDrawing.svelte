<script>
  import { viewableHref } from '../api.js';

  let { viewBox, land, background, overlay = null, label, features, placeLabels = [], labelScale = 1,
    onNavigate = null, loading = false, beginPan = null } = $props();

  let mapWidth = $state(0);
  let mapHeight = $state(0);
  let dragging = $state(false);
  let drag = null;
  let suppressLinkClick = false;
  const frame = $derived(viewBox.trim().split(/\s+/).map(Number));
  const placeScale = $derived(mapWidth && mapHeight
    ? Math.max(labelScale, frame[2] / mapWidth, frame[3] / mapHeight)
    : labelScale);

  // The datasource sends places in priority order. Keep that order when the
  // displayed map is too small to fit all the names at a readable size.
  const visiblePlaces = $derived.by(() => {
    const [left, top, width, height] = frame;
    const occupied = [];
    return placeLabels.filter(place => {
      const box = {
        left: place.x - 4 * placeScale,
        top: place.y - 12 * placeScale,
        right: place.x + (10 + place.text.length * 7) * placeScale,
        bottom: place.y + 9 * placeScale
      };
      if (box.left < left || box.top < top || box.right > left + width || box.bottom > top + height
          || occupied.some(other => box.left < other.right && box.right > other.left
            && box.top < other.bottom && box.bottom > other.top)) return false;
      occupied.push(box);
      return true;
    });
  });

  function panStart(event) {
    if (!event.isPrimary || event.button !== 0) return;
    suppressLinkClick = false;
    if (!beginPan || loading) return;
    const inverse = event.currentTarget.getScreenCTM()?.inverse();
    if (!inverse) return;
    drag = {
      pointer: event.pointerId, x: event.clientX, y: event.clientY,
      inverse, move: beginPan()
    };
  }

  function panMove(event) {
    if (drag?.pointer !== event.pointerId || !beginPan || loading) return;
    if (!dragging) {
      if (Math.hypot(event.clientX - drag.x, event.clientY - drag.y) < 5) return;
      event.currentTarget.setPointerCapture(event.pointerId);
      dragging = true;
      suppressLinkClick = true;
    }
    const start = new DOMPoint(drag.x, drag.y).matrixTransform(drag.inverse);
    const current = new DOMPoint(event.clientX, event.clientY).matrixTransform(drag.inverse);
    drag.move(current.x - start.x, current.y - start.y);
  }

  function panEnd(event) {
    if (drag?.pointer !== event.pointerId) return;
    drag = null;
    dragging = false;
  }

  function follow(event, target) {
    if (suppressLinkClick && event.detail > 0) {
      event.preventDefault();
      return;
    }
    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    if (!loading) onNavigate(target);
  }
</script>

<svg {viewBox} bind:clientWidth={mapWidth} bind:clientHeight={mapHeight}
  class:terrain={background?.terrain} class:pannable={beginPan && !loading} class:dragging style:--label-scale={labelScale}
  onpointerdown={panStart} onpointermove={panMove} onpointerup={panEnd} onpointercancel={panEnd}
  onlostpointercapture={panEnd}
  ondragstart={(event) => { if (beginPan && !loading) event.preventDefault(); }}
  aria-label={label} role={onNavigate ? undefined : 'img'}>
  {#snippet shape(feature)}
    {#if feature.kind === 'point'}
      {#if feature.card}
        <circle class="marker-hit" cx={feature.point[0]} cy={feature.point[1]} r={16 * labelScale} />
      {/if}
      <circle class="marker" cx={feature.point[0]} cy={feature.point[1]} r={8 * labelScale} />
    {:else if feature.kind === 'boundary'}
      <path class="boundary" d={feature.path} />
    {:else if feature.kind === 'course'}
      {#if feature.card}<path class="river-hit" d={feature.path} />{/if}
      <path class="river" d={feature.path} />
    {:else if feature.kind === 'region'}
      <path class="region-fill" d={feature.fillPath} />
      <path class="region-line" d={feature.boundaryPath} />
    {/if}
  {/snippet}
  {#if background}
    <image href={background.url} width={background.width} height={background.height} preserveAspectRatio="none" aria-hidden="true" />
  {/if}
  {#each [].concat(land ?? []) as boundary}
    <path class="land" d={boundary} aria-hidden="true" />
  {/each}
  {#if overlay}
    <image class="overlay" href={overlay.url} width={overlay.width} height={overlay.height}
      preserveAspectRatio="none" aria-hidden="true" />
  {/if}
  {#each features as feature (feature.card ? viewableHref(feature.card) : feature)}
    {#if feature.card}
      <a href={viewableHref(feature.card)} aria-label={`Open ${feature.card.name} card`}
        data-map-card={viewableHref(feature.card)} onclick={(event) => follow(event, feature.card)}>
        {@render shape(feature)}
        {#if feature.label}
          <text class="feature-label" class:point-label={feature.kind === 'point'}
            x={feature.label[0]} y={feature.label[1]} dx={feature.kind === 'point' ? 12 * labelScale : 0}
            dy={feature.kind === 'point' ? -13 * labelScale : 0}>{feature.card.name}</text>
        {/if}
        <title>Open {feature.card.name} card</title>
      </a>
    {:else}
      {@render shape(feature)}
    {/if}
  {/each}
  {#each visiblePlaces as place}
    <g transform={`translate(${place.x} ${place.y}) scale(${placeScale})`}>
      <circle class="place-dot" r="2.25" />
      <text class="place-name" x="5" y="4">{place.text}</text>
    </g>
  {/each}
</svg>

<style>
  svg {
    --map-water: #e4effa;
    --map-land: #f7f6f2;
    --map-border: #b7bab9;
    --map-country: #edc0a3;
    --map-country-border: #965127;
    --map-river: #216fac;
    display: block;
    width: 100%;
    background: var(--map-water);
    border: 1px solid var(--line-strong);
    border-radius: var(--radius);
  }
  .pannable { cursor: grab; touch-action: none; user-select: none; }
  .dragging, .dragging a { cursor: grabbing; }
  path { vector-effect: non-scaling-stroke; }
  .overlay { pointer-events: none; }
  .land { fill: var(--map-land); stroke: var(--map-border); stroke-width: 0.6px; fill-rule: evenodd; }
  .boundary { fill: var(--map-country); stroke: var(--map-country-border); stroke-width: 1.5px; fill-rule: evenodd; }
  .terrain .land { fill: none; stroke: #777; }
  .terrain .boundary { fill-opacity: .3; }
  .place-dot { fill: #252525; stroke: #fff; stroke-width: .8px; pointer-events: none; }
  .place-name { fill: #252525; stroke: #fff; stroke-width: 2px; paint-order: stroke;
    font-size: 13px; pointer-events: none; }
  .region-fill { fill: #78bdf5; }
  .region-line { fill: none; stroke: #1682c7; stroke-width: 1.8px; stroke-linecap: round; stroke-linejoin: round; }
  a:hover .region-line, a:focus-visible .region-line { stroke-width: 3px; }
  .river { fill: none; stroke: var(--map-river); stroke-linecap: round; pointer-events: none; }
  .river { stroke-width: 2.4px; }
  .river-hit { fill: none; stroke: transparent; stroke-width: 12px; }
  .marker-hit { fill: transparent; stroke: transparent; stroke-width: 20px; vector-effect: non-scaling-stroke; }
  .marker { fill: var(--fg); stroke: var(--panel); stroke-width: 1.8px; vector-effect: non-scaling-stroke; }
  a:hover .boundary, a:focus-visible .boundary { stroke-width: 3px; }
  a:hover .river, a:focus-visible .river { stroke-width: 4px; }
  a:hover .marker, a:focus-visible .marker { fill: var(--accent); }
  .feature-label { text-anchor: middle; }
  .feature-label { fill: var(--fg); font-size: calc(20px * var(--label-scale)); font-weight: 650; }
  .point-label { text-anchor: start; }
  @media (max-width: 550px) {
    .feature-label { font-size: calc(30px * var(--label-scale)); }
  }
</style>
