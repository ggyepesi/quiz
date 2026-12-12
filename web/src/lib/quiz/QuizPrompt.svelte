<script>
  import { assetUrl } from '$lib/api.js';
  import ImageCarousel from '$lib/ImageCarousel.svelte';
  import ZoomableImage from '$lib/ZoomableImage.svelte';
  import Self from './QuizPrompt.svelte';

  let { fields, compact = false } = $props();

  function text(field) {
    switch (field.kind) {
      case 'list': return field.values.join(', ');
      case 'refs': return field.refs.map((ref) => ref.name).join(', ');
      case 'ref': return field.ref?.name ?? '';
      case 'link': return field.label || field.url;
      default: return field.value ?? '';
    }
  }
</script>

{#each fields as field}
  {#if field.kind === 'image'}
    {#if compact}<img src={assetUrl(field.url)} alt="" />{/if}
    <ZoomableImage icon={compact} src={assetUrl(field.url)} alt="" />
  {:else if field.kind === 'images'}
    <ImageCarousel urls={field.values} maxWidth={compact ? '120px' : '240px'}
      maxHeight={compact ? '64px' : '180px'} />
  {:else if field.kind === 'inline'}
    {#each field.nodes as node}
      {#if node.name}<span>{node.name}</span>{/if}
      <Self fields={node.fields} {compact} />
    {/each}
  {:else if compact}
    <span class="compact">{text(field)}</span>
  {:else}
    <div class="prompt-line"><span class="label">{field.heading ?? field.name}</span>{text(field)}</div>
  {/if}
{/each}

<style>
  .prompt-line { font-size: 1.3rem; font-weight: 600; display: flex; flex-direction: column; gap: 2px; }
  .label { font-size: 0.66rem; color: var(--faint); text-transform: uppercase; letter-spacing: 0.05em; }
  .compact { overflow-wrap: anywhere; }
  img { max-width: 120px; max-height: 64px; object-fit: contain; }
  @media (max-width: 720px) { img { max-width: 90px; max-height: 52px; } }
</style>
