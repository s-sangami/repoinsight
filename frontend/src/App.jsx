import { Routes, Route, Link, useLocation } from 'react-router-dom'
import Navbar from './components/Navbar'
import InputPage from './pages/InputPage'
import Dashboard from './pages/Dashboard'
import FileDetail from './pages/FileDetail'
import Settings from './pages/Settings'
import Installed from './pages/Installed'
import Onboarding from './pages/Onboarding'
import Chat from './pages/Chat'

function NotFound() {
  return (
    <div className="mx-auto max-w-md p-16 text-center">
      <h1 className="page-title">
        Page not found
      </h1>

      <Link
        to="/"
        className="btn btn-primary mt-6"
      >
        Go to home
      </Link>
    </div>
  )
}

export default function App() {
  const location = useLocation()

  const isChatPage = /^\/chat\/?$/i.test(
    location.pathname
  )

  return (
    <div
      className={
        isChatPage
          ? 'flex h-dvh flex-col overflow-hidden'
          : 'min-h-screen flex flex-col'
      }
    >
      <div className={isChatPage ? 'shrink-0' : 'contents'}>
        <Navbar />
      </div>

      <main
        className={
          isChatPage
            ? 'min-h-0 flex-1 overflow-hidden'
            : 'flex-1'
        }
      >
        <Routes>
          <Route path="/" element={<InputPage />} />

          <Route path="/dashboard" element={<Dashboard />} />

          <Route path="/onboarding" element={<Onboarding />} />

          <Route path="/chat" element={<Chat />} />

          <Route path="/file" element={<FileDetail />} />

          <Route path="/installed" element={<Installed />} />

          <Route
            path="/settings/:owner/:repo"
            element={<Settings />}
          />

          <Route path="*" element={<NotFound />} />
        </Routes>
      </main>

      {!isChatPage && (
        <footer className="py-6 text-center text-xs text-slate-400">
          RepoInsight · Final year project
        </footer>
      )}
    </div>
  )
}