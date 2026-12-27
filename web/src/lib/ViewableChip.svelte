<script>
  import { getViewable, assetUrl, viewableHref } from './api.js';
  import ViewableCard from './ViewableCard.svelte';
  import LinkedText from './LinkedText.svelte';

  let { ref, depth = 0, ancestors = [], onNavigate = null } = $props();
  const navigates = $derived(ref.id && !ref.via && !ref.inline);
  const shown = $derived(ref.ancestorDepth == null ? null : ancestors.at(-1 - ref.ancestorDepth));

  let open = $state(false);
  let loading = $state(false);
  let child = $state(null);
  let missing = $state(false);

  function handleClick(event) {
    if (!onNavigate || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return false;
    event.preventDefault();
    return true;
  }

  function jump(event) {
    if (handleClick(event)) onNavigate(shown);
  }

  async function follow(event) {
    if (!handleClick(event) || loading) return;
    loading = true;
    try {
      const target = await getViewable(ref.type, ref.id, null, () => { missing = true; });
      if (target) await onNavigate(ref, target);
      else open = !missing;
    } catch {
      open = true;
    } finally {
      loading = false;
    }
  }

  async function toggle() {
    open = !open;
    if (open && !child && !loading) {
      if (ref.inline) {
        child = ref.inline;   // a value object — contents embedded, no fetch
      } else {
        loading = true;
        try {
          child = await getViewable(ref.type, ref.id, ref.via, () => { missing = true; });
        } catch {
          child = null;
        } finally {
          loading = false;
        }
      }
    }
  }
</script>

<!-- With neither an id to fetch nor embedded content, nothing is ticked below the
     caption: the chip is the caption alone and does not open. -->
{#if shown}
<a href={'#' + shown.anchor} onclick={jump}>{ref.name}</a>
{:else if missing}
<span class="chip plain" role="status">{ref.name} (not available)</span>
{:else if ref.inline && !ref.name}
<ViewableCard view={ref.inline} {depth} {ancestors} {onNavigate} />
{:else if !ref.id && !ref.inline}
<span class="chip plain">
  {#if ref.thumb}<img class="avatar" src={assetUrl(ref.thumb)} alt="" loading="lazy" />{/if}
  {#if ref.links?.length}
    <span class="name" title={ref.hoverText ?? ref.name}><LinkedText parts={ref.links} text={ref.name} /></span>
  {:else if ref.url}
    <a class="name" href={ref.url} target="_blank" rel="noreferrer" title={ref.hoverText ?? ref.name}>{ref.name} ↗</a>
  {:else}
    <span class="name" title={ref.hoverText ?? ref.name}>{ref.name}</span>
  {/if}
</span>
{:else if navigates}
<div class="chip">
  {#if ref.links?.length || ref.url}
    <div class="head linked-head">
      <a class="card-link" href={viewableHref(ref)} data-sveltekit-reload onclick={follow}
        aria-label={`Open ${ref.name} card`}>→</a>
      {#if ref.thumb}<img class="avatar" src={assetUrl(ref.thumb)} alt="" loading="lazy" />{/if}
      <span class="name">
        {#if ref.links?.length}
          <LinkedText parts={ref.links} text={ref.name} onPlain={follow} />
        {:else}
          <a href={ref.url} target="_blank" rel="noreferrer">{ref.name} ↗</a>
        {/if}
      </span>
    </div>
  {:else}
    <a class="head card-link" href={viewableHref(ref)} data-sveltekit-reload onclick={follow}>
      {#if ref.thumb}<img class="avatar" src={assetUrl(ref.thumb)} alt="" loading="lazy" />{/if}
      <span class="name">{ref.name}</span>
    </a>
  {/if}
  {#if open && !loading}<span class="hint" role="status">Could not load the card</span>{/if}
</div>
{:else}
<div class="chip" class:open>
  {#if ref.links?.length || ref.url}
    <div class="head linked-head">
      <button class="disclosure" onclick={toggle} aria-label={open ? 'collapse' : 'expand'}>
        <span class="tri" class:open>▸</span>
      </button>
      {#if ref.thumb}<img class="avatar" src={assetUrl(ref.thumb)} alt="" loading="lazy" />{/if}
      <span class="name" title={ref.hoverText ?? ref.name}>
        {#if ref.links?.length}
          <LinkedText parts={ref.links} text={ref.name} onPlain={toggle} />
        {:else}
          <a href={ref.url} target="_blank" rel="noreferrer">{ref.name} ↗</a>
        {/if}
      </span>
    </div>
  {:else}
    <button class="head" onclick={toggle}>
      <span class="tri" class:open>▸</span>
      {#if ref.thumb}<img class="avatar" src={assetUrl(ref.thumb)} alt="" loading="lazy" />{/if}
      <span class="name" title={ref.hoverText ?? ref.name}>{ref.name}</span>
    </button>
  {/if}

  {#if open}
    <div class="body">
      {#if loading}
        <span class="hint">Loading…</span>
      {:else if child}
        <ViewableCard view={child} {depth} {ancestors} {onNavigate} />
      {:else}
        <span class="hint">Could not load the card</span>
      {/if}
    </div>
  {/if}
</div>
{/if}

<style>
  .chip { display: inline-block; max-width: 100%; }
  .chip.plain {
    display: inline-flex;
    align-items: baseline;
    gap: 5px;
    padding: 2px 9px;
    border-radius: 12px;
    background: var(--chip-bg);
  }
  .chip.open { display: block; }

  .head {
    display: inline-flex;
    align-items: baseline;
    gap: 5px;
    max-width: 100%;
    text-align: left;
    padding: 2px 9px 2px 6px;
    border-radius: 12px;
    background: var(--chip-bg);
    color: var(--accent);
    font-weight: 500;
  }
  .head:hover { background: var(--chip-hover); }
  .card-link { text-decoration: underline; }
  .linked-head:hover { background: var(--chip-hover); }
  .disclosure {
    display: inline-flex;
    padding: 0;
    border: 0;
    background: none;
    color: inherit;
    font: inherit;
  }

  .tri {
    color: var(--faint);
    font-size: 0.7em;
    transition: transform 0.12s ease;
    flex: none;
  }
  .tri.open { transform: rotate(90deg); color: var(--muted); }

  .avatar {
    flex: none;
    width: 20px;
    height: 20px;
    border-radius: 50%;
    object-fit: cover;
    align-self: center;
    background: var(--chip-hover);
  }

  /* Wrap at word boundaries, not mid-word — a long name like "Emil von Behring" breaks
     at spaces, never one char per line (full name in the title tooltip). */
  .name { overflow-wrap: break-word; word-break: normal; }

  .body {
    margin: 6px 0 8px 9px;
    padding-left: 12px;
    border-left: 2px solid var(--line-strong);
  }
  .hint { color: var(--faint); font-style: italic; }
</style>
