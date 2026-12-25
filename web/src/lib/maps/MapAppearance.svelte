<script>
  let { options, appearance, onChange, disabled = false,
    geometryLayers = [], geometryLayer = '', onGeometryLayerChange, overlayChoices = [] } = $props();

  const overlayScales = $derived([...new Set(overlayChoices.map(choice => choice.scale))]);

  function chooseLayer(event) {
    const select = event.currentTarget;
    const requested = select.value;
    select.value = geometryLayer;
    onGeometryLayerChange(requested);
  }

  function chooseOverlay(event) {
    const select = event.currentTarget;
    const overlay = select.value;
    select.value = appearance.overlay ?? '';
    onChange({ ...appearance, overlay });
  }

  function chooseBackground(event) {
    const select = event.currentTarget;
    const background = select.value;
    select.value = appearance.background;
    onChange({ ...appearance, background });
  }
</script>

{#if options?.backgrounds?.length || options?.placeNames || geometryLayers.length || overlayChoices.length}
  <div class="choices">
    {#if options?.backgrounds?.length}
      <label class="dropdown"><span>Backgrounds</span>
        <select value={appearance.background} {disabled} onchange={chooseBackground}>
          {#each options.backgrounds as background (background.id)}
            <option value={background.id}>{background.label}</option>
          {/each}
        </select>
      </label>
    {/if}
    {#if geometryLayers.length && geometryLayer}
      <label class="dropdown"><span>Layers</span>
        <select value={geometryLayer} {disabled} onchange={chooseLayer}>
          {#each geometryLayers as layer (layer.resource)}
            <option value={layer.resource}>{layer.name}</option>
          {/each}
        </select>
      </label>
    {/if}
    {#if overlayChoices.length}
      <label class="dropdown"><span>Overlays</span>
        <select value={appearance.overlay ?? ''} {disabled} onchange={chooseOverlay}>
          <option value="">None</option>
          {#each overlayScales as scale (scale)}
            <optgroup label={scale}>
              {#each overlayChoices.filter(choice => choice.scale === scale) as choice (choice.id)}
                <option value={choice.id}>{choice.label}</option>
              {/each}
            </optgroup>
          {/each}
        </select>
      </label>
    {/if}
    {#if options?.placeNames}
      <label><input type="checkbox" checked={appearance.placeNames} {disabled}
        onchange={(event) => onChange({ ...appearance, placeNames: event.currentTarget.checked })} /> Place names</label>
    {/if}
  </div>
{/if}

<style>
  .choices { display: flex; flex-wrap: wrap; align-items: center; gap: .6rem 1rem; margin-block: .5rem; }
  label { display: flex; align-items: center; gap: .35rem; }
  .dropdown { max-width: 100%; }
  .dropdown select { min-width: 0; max-width: 16rem; font: inherit; }
</style>
