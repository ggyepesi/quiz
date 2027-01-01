<script>
  import FieldPicker from '$lib/FieldPicker.svelte';

  let { type, fields, choices, sort, onChange, initialDirection } = $props();
  const labels = $derived(new Map(choices.map(({ field, label }) => [field, label])));
  const picked = $derived(sort.map(({ field }) => field));

  function toggle(path, checked) {
    onChange(checked
      ? [...sort, { field: path, direction: initialDirection }]
      : sort.filter(({ field }) => field !== path));
  }

  function move(index, offset) {
    const target = index + offset;
    if (target < 0 || target >= sort.length) return;
    const reordered = [...sort];
    [reordered[target], reordered[index]] = [reordered[index], reordered[target]];
    onChange(reordered);
  }

  function setDirection(index, direction) {
    onChange(sort.map((term, position) => position === index ? { ...term, direction } : term));
  }
</script>

<div class="fields">
  <FieldPicker {type} initialFields={fields} label="Sort" selected={picked} onToggle={toggle}
    canSelect={(_, path) => labels.has(path)}
    canExpand={(_, path) => choices.some(({ field }) => field.startsWith(path + '.'))} />
</div>
{#if sort.length}
  <ol aria-label="Sort order">
    {#each sort as term, index (term.field)}
      <li>
        {#if labels.has(term.field)}
          <label>
            <span>{labels.get(term.field)}</span>
            <select aria-label={'Direction for ' + labels.get(term.field)} value={term.direction}
              onchange={(event) => setDirection(index, event.currentTarget.value)}>
              <option value="ASCENDING">Ascending</option>
              <option value="DESCENDING">Descending</option>
            </select>
          </label>
          <button type="button" disabled={index === 0} onclick={() => move(index, -1)}
            aria-label={'Move ' + labels.get(term.field) + ' up'}>Move up</button>
          <button type="button" disabled={index === sort.length - 1} onclick={() => move(index, 1)}
            aria-label={'Move ' + labels.get(term.field) + ' down'}>Move down</button>
        {:else}
          <span>{term.field} (unavailable)</span>
          <button type="button" onclick={() => toggle(term.field, false)}>Remove</button>
        {/if}
      </li>
    {/each}
  </ol>
{/if}

<style>
  .fields { max-height: 240px; overflow-y: auto; padding: 8px; border: 1px solid var(--line); border-radius: var(--radius-sm); }
  ol { padding-left: 1.6rem; }
  li { margin-bottom: 6px; }
  label { display: inline-flex; gap: 8px; flex-wrap: wrap; align-items: center; }
  select, button { margin: 0 4px; padding: 4px 8px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
</style>
