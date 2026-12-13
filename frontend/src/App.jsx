
import { Routes, Route, Link } from 'react-router-dom'
import Navbar from './components/Navbar'
import InputPage from './pages/InputPage'
import Dashboard from './pages/Dashboard'
import FileDetail from './pages/FileDetail'
import Settings from './pages/Settings'
import Installed from './pages/Installed'
import Onboarding from './pages/Onboarding'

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
  return (
    <div className="min-h-screen flex flex-col">
      <Navbar />

      <main className="flex-1">
        <Routes>
          <Route path="/" element={<InputPage />} />

          <Route path="/dashboard" element={<Dashboard />} />
          <Route path="/onboarding" element={<Onboarding />} />

          <Route path="/file" element={<FileDetail />} />

          <Route path="/installed" element={<Installed />} />

          <Route
            path="/settings/:owner/:repo"
            element={<Settings />}
          />

          <Route path="*" element={<NotFound />} />
        </Routes>
      </main>

      <footer className="py-6 text-center text-xs text-slate-400">
        RepoInsight · Final year project
      </footer>
    </div>
  )
}
