import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
// Self-hosted Figma fonts (Style E), then tokens, so component and page styles that follow can override base rules.
import '@fontsource-variable/funnel-display'
import '@fontsource-variable/funnel-sans'
import '@fontsource-variable/inter'
import './styles/tokens.css'
import App from './app/App'

const root = document.getElementById('root')
if (!root) throw new Error('Missing #root element in index.html')

createRoot(root).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
