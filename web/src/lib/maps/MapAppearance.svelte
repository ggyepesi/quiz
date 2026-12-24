<script>
  let { options, appearance, onChange, disabled = false } = $props();
</script>

{#if options?.backgrounds?.length || options?.placeNames}
  <div class="choices">
    {#if options.backgrounds?.length}
      <label>Background
        <select value={appearance.background} {disabled}
          onchange={(event) => onChange({ ...appearance, background: event.currentTarget.value })}>
          {#each options.backgrounds as background (background.id)}
            <option value={background.id}>{background.label}</option>
          {/each}
        </select>
      </label>
    {/if}
    {#if options.placeNames}
      <label><input type="checkbox" checked={appearance.placeNames} {disabled}
        onchange={(event) => onChange({ ...appearance, placeNames: event.currentTarget.checked })} /> Place names</label>
    {/if}
  </div>
{/if}

<style>
  .choices { display: flex; flex-wrap: wrap; align-items: center; gap: .6rem 1rem; margin-block: .5rem; }
  label { display: flex; align-items: center; gap: .35rem; }
</style>
