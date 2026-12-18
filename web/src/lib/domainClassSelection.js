// Class addresses include their domain. Keep the selection for this browser tab.
const key = 'quiz.selectedClass';

export function rememberClass(type) {
  sessionStorage.setItem(key, type);
}

export function preferredClass(domains) {
  const saved = sessionStorage.getItem(key) ?? '';
  const available = domains.filter((entry) => entry.types?.length);
  const exact = available.find((entry) => entry.types.includes(saved));
  if (exact) return saved;
  const sameDomain = available.find((entry) => saved.startsWith(`${entry.name}:`));
  return (sameDomain ?? available[0])?.types[0] ?? '';
}

export function alphabeticalDomains(domains, name) {
  return [...domains].sort((a, b) => name(a).localeCompare(name(b), undefined, { sensitivity: 'base' }));
}
