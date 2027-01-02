<script>
  import { onMount, tick } from 'svelte';
  import { page } from '$app/state';
  import { getDomains, getList, getViewable, getGroups,
    getMap, viewableHref } from '$lib/api.js';
  import DomainClassPicker from '$lib/DomainClassPicker.svelte';
  import { preferredClass, rememberClass } from '$lib/domainClassSelection.js';
  import SearchHighlight from '$lib/SearchHighlight.svelte';
  import ViewableCard from '$lib/ViewableCard.svelte';
  import CardMap from '$lib/maps/CardMap.svelte';

  let domains = $state([]);
  let type = $state(null);
  let items = $state([]);
  let selected = $state(null);
  let content = $state(null);
  let list = $state(null);
  let returnViews = $state.raw([]);
  let windowCards = $state.raw([]);
  let mapView = $state.raw(null);
  let mapOpening = $state(false);
  let mapLoading = $state(false);
  let mapError = $state('');
  let loadingList = $state(false);
  let loadingCard = $state(false);
  let error = $state(null);
  let q = $state('');

  let groups = $state(null);
  let activeGroup = $state('');
  let listRequest = 0;

  const searchText = $derived(q.trim());
  const searchPattern = $derived(searchText
    ? new RegExp(`(${searchText.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')})`, 'iu') : null);
  const filtered = $derived(searchPattern ? items.filter(item => searchPattern.test(item.name)) : items);
  const isSelected = (item) => selected != null && item.id === selected.id && item.type === selected.type;
  const currentHit = $derived(searchPattern ? filtered.findIndex(isSelected) : -1);
  const canMoveHit = $derived(!loadingList && !loadingCard && !mapView && !!searchPattern
    && (filtered.length > 1 || filtered.length === 1 && currentHit < 0));
  const activeNode = $derived(findGroup(groups, activeGroup));
  const showingGroup = $derived(activeNode && !selected && !mapView && !loadingList && !loadingCard);
  // Keep the originating card's disclosures and tabs alive while Back can return to it.
  const cards = $derived([...new Set([...windowCards, ...returnViews.map(view => view.card), selected].filter(Boolean))]);

  function findGroup(node, name) {
    if (!node || !name) return null;
    if (node.fullName === name) return node;
    for (const child of node.children ?? []) {
      const found = findGroup(child, name);
      if (found) return found;
    }
    return null;
  }

  onMount(async () => {
    try {
      domains = (await getDomains()) ?? [];
      const linkedType = page.url.searchParams.get('type');
      const linkedId = page.url.searchParams.get('id');
      const preferred = domains.some((entry) => entry.types.includes(linkedType)) ? linkedType : preferredClass(domains);
      if (preferred) {
        rememberClass(preferred);
        await selectType(preferred);
      }
      if (linkedType && linkedId) await open({ type: linkedType, id: linkedId });
    } catch (e) {
      error = 'Cannot reach the API. Is ViewableServerMain running on :7070?';
    }
  });

  function selectType(t, group = '') {
    type = t;
    q = '';
    groups = null;
    return loadScope(group, true);
  }

  function selectGroup(group) {
    if (showingGroup && activeGroup === group) return;
    return visitScope(() => loadScope(group));
  }

  async function loadScope(group, readGroups = false) {
    const request = ++listRequest;
    activeGroup = group;
    selected = null;
    loadingList = true;
    try {
      const [list, tree] = await Promise.all([
        getList(type, group),
        readGroups ? getGroups(type).catch(() => null) : groups
      ]);
      if (request !== listRequest) return;
      items = list ?? [];
      groups = tree;
    } finally {
      if (request === listRequest) loadingList = false;
    }
  }

  async function open(item, loaded = null, selectClass = false) {
    loadingCard = true;
    try {
      const target = item.group ? item
        : windowCards.find(card => card.type === item.type && card.id === item.id)
          ?? loaded ?? await getViewable(item.type, item.id);
      if (target?.group) {
        q = '';
        if (type !== target.type) await selectType(target.type, target.group);
        else await loadScope(target.group);
        return;
      }
      if (selectClass && item.type !== type && domains.some(entry => entry.types.includes(item.type))) {
        await selectType(item.type);
      }
      selected = target;
    } finally {
      loadingCard = false;
    }
  }

  function selectClass(t) {
    if (t === type) return;
    return visitScope(() => selectType(t));
  }

  function selectCard(item) {
    if (isSelected(item) && !mapView) return open(item);
    return navigate(item, null, selected);
  }

  async function visitScope(change) {
    const origin = navigationOrigin(selected);
    returnViews = [...returnViews, origin];
    mapView = null;
    mapError = '';
    try {
      await change();
      await tick();
      content.scrollTop = 0;
      list.scrollTop = 0;
    } catch (failure) {
      await goBack();
      throw failure;
    }
  }

  async function moveHit(direction) {
    if (!canMoveHit) return;
    const count = filtered.length;
    const index = currentHit < 0 ? (direction > 0 ? 0 : count - 1) : (currentHit + direction + count) % count;
    const item = filtered[index];
    await navigate(item, null, selected);
    await tick();
    content.scrollTop = 0;
    list.querySelector('[aria-current="true"]')?.scrollIntoView({ block: 'nearest' });
  }

  function searchKey(event) {
    if (event.key !== 'Enter' || event.isComposing || !canMoveHit) return;
    event.preventDefault();
    return moveHit(event.shiftKey ? -1 : 1);
  }

  function showList() {
    return visitScope(() => {
      if (showingGroup) return loadScope('');
      selected = null;
    });
  }

  function navigationOrigin(card, mapFocus = null) {
    const fromCurrentScope = !card || card === selected || card.type === type;
    return { card, type: fromCurrentScope ? type : card.type,
      group: fromCurrentScope ? activeGroup : '', query: fromCurrentScope ? q : '', scrollTop: content.scrollTop,
      listScrollTop: list.scrollTop, map: mapView, mapFocus };
  }

  async function showMap(card, field) {
    if (mapOpening) return;
    mapOpening = true;
    try {
      const view = await mapViewForCard(card, field ? { field } : {});
      if (selected !== card) return;
      returnViews = [...returnViews, { ...navigationOrigin(card), mapField: field }];
      mapError = '';
      mapView = view;
      await tick();
      content.scrollTop = 0;
      content.querySelector('#browse-map-title')?.focus({ preventScroll: true });
    } catch {
      if (selected === card) mapError = 'Could not open the map.';
    } finally {
      mapOpening = false;
    }
  }

  async function mapViewForCard(card, options) {
    let missing = false;
    const result = await getMap(card, options, () => { missing = true; });
    if (!result) throw new Error(missing && options?.geometryLayer
      ? `No map in this layer for ${card.name}.` : 'Map geometry unavailable.');
    const { viewBox, background, land, area, point, course, outsideFrame, source, contextSource, sourceCard,
      presentation, appearance, appearanceOptions, placeLabels, geometryLayers, overlayChoices, overlay } = result;
    const title = `${card.name} map`;
    if (!viewBox) return { map: { title, presentation }, extent: null, fieldTab: null };
    const context = (result.context ?? []).map(feature => {
      const { domain, type, id } = feature.card;
      const address = domain ? `${domain}:${type}` : type;
      return {
        ...feature,
        kind: feature.point ? 'point' : 'boundary',
        card: { type: address, id, name: feature.name },
        path: feature.outline,
        label: feature.point
      };
    });
    const feature = course ? { kind: 'course', card, path: course }
      : point ? { kind: 'point', card, point, label: point }
        : area.boundaryPath ? { kind: 'region', card, fillPath: area.fillPath, boundaryPath: area.boundaryPath }
          : { kind: 'boundary', card, path: area.fillPath };
    const extent = result.extent || 'full';
    const extents = result.extents?.length
      ? Object.fromEntries(result.extents.map(choice => [choice.id, { label: choice.label }]))
      : { [extent]: { label: course ? 'Full course' : card.name } };
    extents[extent].viewBox = viewBox;
    for (const related of context) {
      extents[`${related.card.type}/${related.card.id}`] = { label: related.card.name, viewBox: related.viewBox };
    }
    return {
      extent, sourceExtent: result.extent, fieldTab: null, appearance, field: options?.field, viewport: fitViewport,
      geometryLayer: result.geometryLayer ?? '',
      map: { title, viewBox, extents, background, land, presentation, appearanceOptions, placeLabels, geometryLayers, overlayChoices, overlay,
        features: [...context.filter(related => related.kind === 'boundary'), feature,
          ...context.filter(related => related.kind === 'point')],
        outsideFrame, source, contextSource, sourceCard }
    };
  }

  const fitViewport = { zoom: 100, x: 0, y: 0 };

  function selectMapExtent(extent) {
    if (extent === mapView.extent) return;
    if (mapView.map.extents[extent].viewBox) {
      mapView = { ...mapView, extent, viewport: fitViewport };
    } else {
      return changeMap({ ...mapView.appearance, extent }, null, fitViewport);
    }
  }

  function selectMapAppearance(appearance) {
    const { sourceExtent, extent } = mapView;
    return changeMap(sourceExtent ? { ...appearance, extent: sourceExtent } : appearance, extent);
  }

  function selectGeometryLayer(geometryLayer) {
    const { sourceExtent, extent, appearance } = mapView;
    const options = { ...appearance, geometryLayer };
    if (sourceExtent) options.extent = sourceExtent;
    return changeMap(options, extent);
  }

  async function changeMap(options, focus = null, viewport = mapView.viewport) {
    const origin = mapView.map;
    mapLoading = true;
    mapError = '';
    try {
      const request = { geometryLayer: mapView.geometryLayer, ...options };
      if (mapView.field) request.field = mapView.field;
      const view = await mapViewForCard(selected, request);
      if (mapView?.map === origin) {
        const extent = view.map.extents?.[focus]?.viewBox ? focus : view.extent;
        mapView = { ...view, extent, viewport, fieldTab: mapView.fieldTab };
      }
    } catch (failure) {
      if (mapView?.map === origin) mapError = failure.message || 'Could not change the map.';
    } finally {
      mapLoading = false;
    }
  }

  async function openMapCard(target) {
    const origin = mapView;
    mapError = '';
    mapLoading = true;
    try {
      const card = await getViewable(target.type, target.id);
      if (mapView !== origin) return;
      if (card) await navigate(target, card, selected, viewableHref(target));
      else mapError = `Could not open the ${target.name} card.`;
    } catch {
      if (mapView === origin) mapError = `Could not open the ${target.name} card.`;
    } finally {
      mapLoading = false;
    }
  }

  async function navigate(target, card, from, mapFocus = null) {
    const origin = navigationOrigin(from, mapFocus);
    returnViews = [...returnViews, origin];
    try {
      if (!target.anchor) await open(target, card, true);
    } catch (failure) {
      returnViews = returnViews.filter(view => view !== origin);
      throw failure;
    }
    mapView = null;
    await tick();
    if (target.anchor) {
      const shown = document.getElementById(target.anchor);
      shown.focus({ preventScroll: true });
      shown.scrollIntoView();
    } else {
      content.scrollTop = 0;
    }
  }

  async function goBack() {
    const origin = returnViews.at(-1);
    if (!origin) return;
    mapError = '';
    if (origin.type !== type) await selectType(origin.type, origin.group);
    else if (origin.group !== activeGroup) await loadScope(origin.group);
    q = origin.query;
    selected = origin.card;
    mapView = origin.map;
    returnViews = returnViews.slice(0, -1);
    await tick();
    content.scrollTop = origin.scrollTop;
    list.scrollTop = origin.listScrollTop;
    if (origin.mapFocus) {
      content.querySelector(`[data-map-card="${CSS.escape(origin.mapFocus)}"]`)?.focus({ preventScroll: true });
    } else if (origin.mapField != null) {
      const buttons = content.querySelectorAll(`[data-map-field="${CSS.escape(origin.mapField)}"]`);
      [...buttons].find((button) => button.getClientRects().length)?.focus({ preventScroll: true });
    }
  }

  async function cardWindowChanged(card, opened) {
    if (opened) {
      windowCards = [...windowCards, card];
    } else {
      if (selected !== card) await open(card, card, true);
      windowCards = windowCards.filter(entry => entry !== card);
    }
  }
</script>

{#snippet instanceRows(groupMembers)}
  {#if activeGroup && !items.length}
    <p class="hint">No instances in this group.</p>
  {:else}
    {#each filtered as item}
      <button class="row" class:active={isSelected(item)} class:member-link={groupMembers}
        aria-current={isSelected(item) ? 'true' : undefined} onclick={() => selectCard(item)} title={item.name}>
        <SearchHighlight text={item.name} pattern={searchPattern} />
      </button>
    {/each}
  {/if}
{/snippet}

<div class="app">

  {#if error}
    <div class="banner">{error}</div>
  {/if}

  <div class="browse-navigation">
    <button class="card-back" onclick={goBack} disabled={!returnViews.length || loadingList || loadingCard}>← Back</button>
    {#if (selected || showingGroup) && !mapView && !loadingCard}
      <button class="back-mobile" onclick={showList}>List</button>
    {/if}
  </div>

  <div class="body" class:show-detail={!!selected || !!showingGroup}>
    <aside class="sidebar">
      <div class="choose">
        <DomainClassPicker {domains} {type} onselect={selectClass}
          groupRoot={groups} group={activeGroup} onSelectGroup={selectGroup} />
      </div>
      <div class="search">
        <input type="search" aria-label="Search instance names" placeholder="Search…" bind:value={q} onkeydown={searchKey} />
        {#if searchPattern}
          <div class="search-results">
            <span role="status" aria-atomic="true" class="hit-count">
              {#if loadingList}Searching…
              {:else if currentHit >= 0}{currentHit + 1} of {filtered.length} {filtered.length === 1 ? 'hit' : 'hits'}
              {:else if filtered.length === 1}1 hit
              {:else}{filtered.length} hits{/if}
            </span>
            <button type="button" title="Previous hit (Shift+Enter)" aria-label="Previous hit"
              disabled={!canMoveHit} onclick={() => moveHit(-1)}>↑</button>
            <button type="button" title="Next hit (Enter)" aria-label="Next hit"
              disabled={!canMoveHit} onclick={() => moveHit(1)}>↓</button>
          </div>
        {/if}
      </div>
      <div class="list" bind:this={list}>
        {#if loadingList}
          <p class="hint">Loading…</p>
        {:else if !showingGroup}
          {@render instanceRows(false)}
        {/if}
      </div>
      {#if !loadingList && !searchPattern}
        <div class="count">{items.length} {items.length === 1 ? 'instance' : 'instances'}</div>
      {/if}
    </aside>

    <main class="content" bind:this={content}>
      {#if loadingCard}
        <p class="hint center">Loading…</p>
      {:else if !selected && !mapView && !showingGroup}
        <div class="empty">
          <div class="empty-mark">◵</div>
          <p>Select an item to view its card.</p>
        </div>
      {/if}
      {#if cards.length || showingGroup}
        <div class="content-inner" class:empty-dock={(!selected && !showingGroup) || loadingCard}>
          {#if mapView}
            <CardMap map={mapView.map} extent={mapView.extent} appearance={mapView.appearance} loading={mapLoading}
              bind:fieldTab={() => mapView?.fieldTab, (fieldTab) => { mapView = { ...mapView, fieldTab }; }}
              setExtent={selectMapExtent} setAppearance={selectMapAppearance}
              geometryLayer={mapView.geometryLayer} setGeometryLayer={selectGeometryLayer}
              viewport={mapView.viewport} setViewport={(viewport) => { mapView = { ...mapView, viewport }; }}
              onNavigate={openMapCard} />
          {/if}
          {#if showingGroup}
            <section class="group-detail" aria-labelledby="selected-group">
              <h1 id="selected-group">{activeNode.name}</h1>
              {#if activeNode.children?.length}
                <section aria-labelledby="child-groups">
                  <h2 id="child-groups">Child groups</h2>
                  {#each activeNode.children as child}
                    <button class="row" onclick={() => navigate({ type, group: child.fullName }, null, null)}>
                      {child.name} ({child.count})
                    </button>
                  {/each}
                </section>
              {/if}
              <section aria-labelledby="group-members">
                <h2 id="group-members">Members ({items.length})</h2>
                {@render instanceRows(true)}
              </section>
            </section>
          {/if}
          {#if mapError}<p class="hint" role="alert">{mapError}</p>{/if}
          {#each cards as card (card)}
            <ViewableCard view={card} heading={true} dockVisible={card === selected && !mapView && !loadingCard}
              searchPattern={card === selected && currentHit >= 0 ? searchPattern : null}
              onNavigate={(target, loaded) => navigate(target, loaded, card)}
              onShowMap={(field) => showMap(card, field)} {mapOpening}
              onWindowChange={(opened) => cardWindowChanged(card, opened)} />
          {/each}
        </div>
      {/if}
    </main>
  </div>
</div>

<style>
  .app { display: flex; flex-direction: column; height: 100%; overflow-x: hidden; }

  .banner {
    background: #fff4f4;
    color: #b42318;
    border-bottom: 1px solid #f3c9c4;
    padding: 8px 20px;
    font-size: 13px;
  }

  .body {
    flex: 1;
    display: grid;
    grid-template-columns: 300px 1fr;
    min-height: 0;
  }

  .sidebar {
    display: flex;
    flex-direction: column;
    min-height: 0;
    min-width: 0;
    border-right: 1px solid var(--line);
    background: var(--panel);
  }
  .choose { padding: 12px 12px 0; }
  .search { padding: 12px; border-bottom: 1px solid var(--line); }
  .search input {
    width: 100%;
    padding: 8px 10px;
    border: 1px solid var(--line-strong);
    border-radius: var(--radius-sm);
    outline: none;
  }
  .search input:focus { border-color: var(--accent); box-shadow: 0 0 0 3px var(--accent-weak); }
  .search-results { display: flex; align-items: center; gap: 6px; margin-top: 6px; }
  .hit-count { flex: 1; font-size: 13px; color: var(--muted); }
  .search-results button {
    width: 36px;
    height: 36px;
    border: 1px solid var(--line-strong);
    border-radius: var(--radius-sm);
    font-size: 17px;
  }
  .search-results button:hover:not(:disabled) { background: var(--accent-weak); }
  .search-results button:disabled { opacity: 0.45; cursor: default; }

  .list { flex: 1; overflow-y: auto; padding: 6px; }
  .row {
    display: block;
    width: 100%;
    text-align: left;
    padding: 7px 10px;
    border-radius: var(--radius-sm);
    color: var(--fg);
    line-height: 1.35;
    overflow-wrap: anywhere;
  }
  .row:hover { background: var(--chip-bg); }
  .row.member-link { color: var(--accent); }
  .row.active { background: var(--accent-weak); color: var(--accent); font-weight: 550; }

  .count { padding: 8px 12px; border-top: 1px solid var(--line); color: var(--faint); font-size: 12px; }

  .content { overflow-y: auto; min-height: 0; min-width: 0; }
  .browse-navigation { display: flex; gap: 12px; padding: 6px 12px; border-bottom: 1px solid var(--line); }
  .card-back { color: var(--accent); }
  .card-back:disabled { color: var(--faint); cursor: default; }
  .content-inner { max-width: 720px; margin: 0 auto; padding: 26px 24px; }
  .content-inner.empty-dock { padding: 0; }
  .group-detail h1 { margin: 0 0 18px; font-size: 24px; }
  .group-detail h2 { margin: 16px 0 6px; font-size: 15px; }

  .hint { color: var(--muted); }
  .hint.center { text-align: center; padding-top: 40px; }

  .empty {
    height: 100%;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 8px;
    color: var(--faint);
  }
  .empty-mark { font-size: 34px; opacity: 0.5; }

  .back-mobile {
    display: none;
    color: var(--accent);
    font-weight: 600;
  }

  /* Phone: single column master-detail (list, then card with a back link) */
  @media (max-width: 720px) {
    .body { grid-template-columns: 1fr; }
    .sidebar { border-right: none; }
    .content { display: none; }
    .content-inner { padding: 16px 14px; }

    .body.show-detail { grid-template-rows: auto minmax(0, 1fr); }
    .body.show-detail .sidebar > :not(.search) { display: none; }
    .body.show-detail .content { display: block; }
    .back-mobile { display: inline-block; }
  }
</style>
