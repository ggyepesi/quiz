<script>
  import { viewableHref } from '../api.js';

  let { viewBox, land, background, label, features, placeLabels = [], labelScale = 1,
    onNavigate = null, loading = false } = $props();

  function follow(event, target) {
    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    if (!loading) onNavigate(target);
  }
</script>

<svg {viewBox} class:terrain={background?.terrain} style:--label-scale={labelScale}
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
  {#each placeLabels as place}
    <circle class="place-dot" cx={place.x} cy={place.y} r={2.25 * labelScale} />
    <text class="place-name" x={place.x} y={place.y} dx={5 * labelScale} dy={4 * labelScale}>{place.text}</text>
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
  path { vector-effect: non-scaling-stroke; }
  .land { fill: var(--map-land); stroke: var(--map-border); stroke-width: 0.6px; fill-rule: evenodd; }
  .boundary { fill: var(--map-country); stroke: var(--map-country-border); stroke-width: 1.5px; fill-rule: evenodd; }
  .terrain .land { fill: none; stroke: #777; }
  .terrain .boundary { fill-opacity: .3; }
  .place-dot { fill: #252525; stroke: #fff; stroke-width: .8px; pointer-events: none; }
  .place-name { fill: #252525; stroke: #fff; stroke-width: 2px; paint-order: stroke;
    font-size: calc(13px * var(--label-scale)); pointer-events: none; }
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
