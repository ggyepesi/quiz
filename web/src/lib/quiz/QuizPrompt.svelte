<script>
  import { assetUrl } from '$lib/api.js';
  import ImageCarousel from '$lib/ImageCarousel.svelte';
  import LinkedText from '$lib/LinkedText.svelte';
  import ZoomableImage from '$lib/ZoomableImage.svelte';
  import BlindMapClue from './BlindMapClue.svelte';
  import Self from './QuizPrompt.svelte';

  let { fields, compact = false, onFailure = null } = $props();

  function imageFailure(field) {
    if (!onFailure) return null;
    return (retry) => onFailure({
      message: `Couldn’t load the prompt image for ${field.heading ?? field.name}.`,
      retry
    });
  }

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

{#snippet value(field)}
  {#if field.kind === 'linked-text'}
    <LinkedText parts={field.links} text={field.value} />
  {:else if field.kind === 'link' && field.url}
    <LinkedText parts={[{ text: field.label || field.url, url: field.url }]} />
  {:else}
    {text(field)}
  {/if}
{/snippet}

{#each fields as field}
  {#if field.kind === 'blind-map'}
    {#key field.url}
      <BlindMapClue url={field.url} {onFailure} />
    {/key}
  {:else if field.kind === 'image'}
    <ZoomableImage icon={compact} src={assetUrl(field.url)} alt="" onImageError={imageFailure(field)}
      maxWidth={compact ? 'var(--quiz-image-width, 120px)' : undefined}
      maxHeight={compact ? 'var(--quiz-image-height, 64px)' : undefined} />
  {:else if field.kind === 'images'}
    <ImageCarousel urls={field.values} onImageError={imageFailure(field)} maxWidth={compact ? '120px' : '240px'}
      maxHeight={compact ? '64px' : '180px'} />
  {:else if field.kind === 'inline'}
    {#each field.nodes as node}
      {#if node.name}<span>{node.name}</span>{/if}
      <Self fields={node.fields} {compact} {onFailure} />
    {/each}
  {:else if compact}
    <span class="compact">{@render value(field)}</span>
  {:else}
    <div class="prompt-line"><span class="label">{field.heading ?? field.name}</span>{@render value(field)}</div>
  {/if}
{/each}

<style>
  .prompt-line { font-size: 1.3rem; font-weight: 600; display: flex; flex-direction: column; gap: 2px; }
  .label { font-size: 0.66rem; color: var(--faint); text-transform: uppercase; letter-spacing: 0.05em; }
  .compact { overflow-wrap: anywhere; }
</style>
