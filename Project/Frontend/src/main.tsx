import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
// Tokens first, so component and page styles that follow can override base rules.
import './styles/tokens.css'
import App from './app/App'

const root = document.getElementById('root')
if (!root) throw new Error('Missing #root element in index.html')

createRoot(root).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
