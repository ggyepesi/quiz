<script>
  import { getBlindMap, getBlindMapLayer } from '$lib/api.js';
  import MapDrawing from '$lib/maps/MapDrawing.svelte';
  import ZoomableImage from '$lib/ZoomableImage.svelte';

  let { url } = $props();
  let attempt = $state(0);
  let drawing = $state(null);
  let failed = $state(false);

  $effect(() => {
    attempt;
    const controller = new AbortController();
    drawing = null;
    failed = false;
    getBlindMap(url, controller.signal).then(async result => {
      const layer = await getBlindMapLayer(result.layer);
      if (!controller.signal.aborted) drawing = { ...result, ...layer };
    }).catch(() => {
      if (!controller.signal.aborted) failed = true;
    });
    return () => controller.abort();
  });
</script>

{#if drawing}
  <div class="clue">
    <ZoomableImage>
      {#snippet graphic()}
        <MapDrawing viewBox={drawing.viewBox} land={drawing.land} background={drawing.background}
          placeLabels={drawing.placeLabels} label="Blind map" features={[drawing.feature]} />
      {/snippet}
    </ZoomableImage>
  </div>
{:else if failed}
  <p role="status">Couldn’t load the map clue.</p>
  <button onclick={() => attempt++}>Retry map</button>
{:else}
  <p role="status">Loading map clue…</p>
{/if}

<style>
  .clue { width: 100%; }
</style>
