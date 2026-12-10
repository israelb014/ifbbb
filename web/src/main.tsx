import { render } from 'preact';
import { App } from './app';
import { isTauri } from './util';
import './styles.css';

render(<App />, document.getElementById('app')!);

if ('serviceWorker' in navigator && !isTauri() && (location.protocol === 'https:' || location.hostname === 'localhost')) {
  window.addEventListener('load', () => {
    navigator.serviceWorker.register('./sw.js', { scope: './' }).catch(() => { /* ignore */ });
  });
}
