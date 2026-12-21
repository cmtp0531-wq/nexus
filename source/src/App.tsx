import { StoreProvider, useStore } from './store'
import { Sidebar } from './components/Sidebar'
import { ChatScreen } from './components/ChatScreen'
import { SearchScreen } from './components/SearchScreen'
import { AutomationScreen } from './components/AutomationScreen'
import { ImageStudio } from './components/ImageStudio'
import { ArtifactsScreen } from './components/ArtifactsScreen'
import { ModelsScreen } from './components/ModelsScreen'
import { AgentsScreen } from './components/AgentsScreen'
import { VoiceScreen } from './components/VoiceScreen'
import { ArtifactViewerOverlay } from './components/ArtifactViewer'

function Shell() {
  const s = useStore()
  return (
    <div className={`app ${s.sidebarOpen ? 'sidebar-open' : 'sidebar-closed'} ${s.isMobile ? 'mobile' : 'desktop'}`}>
      <Sidebar />
      <main className="main">
        {s.screen === 'chat' && <ChatScreen />}
        {s.screen === 'search' && <SearchScreen />}
        {s.screen === 'automation' && <AutomationScreen />}
        {s.screen === 'image' && <ImageStudio />}
        {s.screen === 'artifacts' && <ArtifactsScreen />}
        {s.screen === 'models' && <ModelsScreen />}
        {s.screen === 'agents' && <AgentsScreen />}
        {s.screen === 'voice' && <VoiceScreen />}
      </main>
      <ArtifactViewerOverlay />
      {s.toast && <div className="toast">{s.toast}</div>}
    </div>
  )
}

export default function App() {
  return (
    <StoreProvider>
      <Shell />
    </StoreProvider>
  )
}
