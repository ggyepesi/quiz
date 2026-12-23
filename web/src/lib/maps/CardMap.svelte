<script>
  import { viewableHref } from '../api.js';

  let { map, extent, setExtent, onNavigate, loading = false } = $props();

  const viewBox = $derived(map.extents[extent].viewBox);
  // Keep the labels and point readable at each extent as the SVG zooms.
  const labelScale = $derived(Number(viewBox.split(' ')[2]) / Number(Object.values(map.extents)[0].viewBox.split(' ')[2]));

  function follow(event, target) {
    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    if (!loading) onNavigate(target);
  }
</script>

<section class="map" aria-labelledby="browse-map-title" aria-busy={loading}>
  <header>
    <h2 id="browse-map-title" tabindex="-1">{map.title}</h2>
    {#if Object.keys(map.extents).length > 1}
      <div class="extents" role="group" aria-label="Map extent">
        {#each Object.entries(map.extents) as [key, option]}
          <button aria-pressed={extent === key} disabled={loading}
            onclick={() => setExtent(key)}>{option.label}</button>
        {/each}
      </div>
    {/if}
  </header>

  <svg {viewBox} style:--label-scale={labelScale} aria-label={map.title}>
    {#if map.background}
      <image href={map.background.url} width={map.background.width} height={map.background.height} aria-hidden="true" />
    {/if}
    {#each [].concat(map.land ?? []) as boundary}
      <path class="land" d={boundary} aria-hidden="true" />
    {/each}
    {#each map.features as feature (`${feature.card.type}/${feature.card.id}`)}
      <a href={viewableHref(feature.card)} aria-label={`Open ${feature.card.name} card`}
        data-map-card={viewableHref(feature.card)} onclick={(event) => follow(event, feature.card)}>
        {#if feature.kind === 'point'}
          <circle class="marker-hit" cx={feature.point[0]} cy={feature.point[1]} r={16 * labelScale} />
          <circle class="marker" cx={feature.point[0]} cy={feature.point[1]} r={8 * labelScale} />
        {:else if feature.kind === 'boundary'}
          <path class="boundary" d={feature.path} />
        {:else if feature.kind === 'course'}
          <path class="river-hit" d={feature.path} />
          <path class="river" d={feature.path} />
        {:else if feature.kind === 'region'}
          <path class="region-fill" d={feature.fillPath} />
          <path class="region-line" d={feature.boundaryPath} />
        {/if}
        {#if feature.label}
          <text class="feature-label" class:point-label={feature.kind === 'point'}
            x={feature.label[0]} y={feature.label[1]} dx={feature.kind === 'point' ? 12 * labelScale : 0}
            dy={feature.kind === 'point' ? -13 * labelScale : 0}>{feature.card.name}</text>
        {/if}
        <title>Open {feature.card.name} card</title>
      </a>
    {/each}
  </svg>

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
  {#if map.outsideFrame?.length}
    <p class="sources">Parts beyond this view include {map.outsideFrame.join(', ')}.</p>
  {/if}
</section>

<style>
  .map {
    --map-water: #e4effa;
    --map-land: #f7f6f2;
    --map-border: #b7bab9;
    --map-country: #edc0a3;
    --map-country-border: #965127;
    --map-river: #216fac;
  }
  header { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; }
  h2 { font-size: 1.15rem; margin: 0; }
  .extents { display: flex; flex-wrap: wrap; gap: 4px; }
  .extents button { padding: 5px 9px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .extents button[aria-pressed="true"] { background: var(--accent-weak); color: var(--accent); border-color: var(--accent); }
  svg {
    display: block;
    margin-top: 12px;
    width: 100%;
    background: var(--map-water);
    border: 1px solid var(--line-strong);
    border-radius: var(--radius);
  }
  path { vector-effect: non-scaling-stroke; }
  .land { fill: var(--map-land); stroke: var(--map-border); stroke-width: 0.6px; fill-rule: evenodd; }
  .boundary { fill: var(--map-country); stroke: var(--map-country-border); stroke-width: 1.5px; fill-rule: evenodd; }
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
  .sources { color: var(--muted); font-size: 12px; margin: 9px 0 0; }
  @media (max-width: 550px) {
    .feature-label { font-size: calc(30px * var(--label-scale)); }
  }
</style>
