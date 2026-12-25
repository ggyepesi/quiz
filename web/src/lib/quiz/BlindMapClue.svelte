<script>
  import { getBlindMap, getBlindMapLayer } from '$lib/api.js';
  import MapDrawing from '$lib/maps/MapDrawing.svelte';
  import ZoomableImage from '$lib/ZoomableImage.svelte';

  let { url, onFailure = null } = $props();
  let attempt = $state(0);
  let drawing = $state(null);
  let failed = $state(false);

  function retry() {
    attempt++;
  }

  $effect(() => {
    attempt;
    const controller = new AbortController();
    drawing = null;
    failed = false;
    getBlindMap(url, controller.signal).then(async result => {
      const layer = await getBlindMapLayer(result.layer);
      if (!controller.signal.aborted) drawing = { ...result, ...layer };
    }).catch(() => {
      if (controller.signal.aborted) return;
      failed = true;
      onFailure?.({ message: 'Couldn’t load the map clue.', retry, retryLabel: 'Retry map' });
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
  {#if onFailure}
    <p role="status">Map unavailable</p>
  {:else}
    <p role="status">Couldn’t load the map clue.</p>
    <button onclick={retry}>Retry map</button>
  {/if}
{:else}
  <p role="status">Loading map clue…</p>
{/if}

<style>
  .clue { width: 100%; }
</style>
