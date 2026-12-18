import { writable } from 'svelte/store';

const key = 'quiz.showSourceFields';
export const showSourceFields = writable(true);

export function restoreSourceFieldVisibility() {
  showSourceFields.set(localStorage.getItem(key) !== 'false');
}

export function setSourceFieldVisibility(visible) {
  showSourceFields.set(visible);
  localStorage.setItem(key, String(visible));
}
