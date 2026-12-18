<script>
  import { typeLabel } from '$lib/api.js';
  import { alphabeticalDomains, rememberClass } from '$lib/domainClassSelection.js';

  // Choose a domain, then one of its classes. Choosing a domain opens its first class.
  let {
    domains = [], type = '', onselect,
    groupRoot = null, group = '', onSelectGroup
  } = $props();

  const domainOf = (t) => domains.find((d) => d.types?.includes(t));
  const current = $derived(domainOf(type) ?? null);
  const options = $derived(alphabeticalDomains(domains.filter((d) => d.types?.length), (d) => d.name));

  const groupOptions = $derived(groupChoices(groupRoot?.children ?? []));

  function groupChoices(nodes, parents = []) {
    return nodes.flatMap((node) => {
      const path = [...parents, node.name];
      const children = groupChoices(node.children ?? [], path);
      if (node.role === 'FACET') return children;
      return [{ id: node.fullName, label: path.join(' › '), count: node.count }, ...children];
    });
  }

  function chooseDomain(name) {
    const domain = domains.find((d) => d.name === name);
    if (domain?.types?.length) chooseClass(domain.types[0]);
  }

  function chooseClass(type) {
    rememberClass(type);
    onselect(type);
  }
</script>

<div class="picker">
  <label>
    <span>Domain</span>
    <select value={current?.name ?? ''} onchange={(e) => chooseDomain(e.currentTarget.value)}>
      {#if !current}<option value="" disabled>Choose…</option>{/if}
      {#each options as d}
        <option value={d.name}>{d.name}</option>
      {/each}
    </select>
  </label>
  <label>
    <span>Class</span>
    <select value={type} disabled={!current} onchange={(e) => chooseClass(e.currentTarget.value)}>
      {#each current?.types ?? [] as t}
        <option value={t}>{typeLabel(t)}</option>
      {/each}
    </select>
  </label>
  {#if onSelectGroup}
    <label class="group">
      <span>Group</span>
      <select value={group} disabled={!groupOptions.length}
        onchange={(e) => onSelectGroup(e.currentTarget.value)}>
        <option value="">All instances</option>
        {#each groupOptions as option}
          <option value={option.id}>{option.label} ({option.count})</option>
        {/each}
      </select>
    </label>
  {/if}
</div>

<style>
  .picker { display: flex; gap: 10px; flex-wrap: wrap; }
  label { display: flex; flex-direction: column; gap: 3px; flex: 1 1 120px; min-width: 0; }
  .group { flex-basis: 100%; }
  span { font-size: 12px; color: var(--muted); }
  select {
    padding: 5px 8px;
    border: 1px solid var(--line-strong);
    border-radius: var(--radius-sm);
    background: var(--panel);
    color: var(--fg);
    outline: none;
    min-width: 0;
  }
  select:focus { border-color: var(--accent); box-shadow: 0 0 0 3px var(--accent-weak); }
</style>
