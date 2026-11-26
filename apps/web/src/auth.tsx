import { createContext, useContext, useEffect, useState, type ReactNode } from 'react'
import { api, login as apiLogin, logout as apiLogout, refreshSession, type Schemas } from './api/client'

type Me = Schemas['Me']
type Auth = {
  me: Me | null
  loading: boolean
  can: (permission: string) => boolean
  login: (username: string, password: string) => Promise<void>
  logout: () => Promise<void>
}

const AuthContext = createContext<Auth | null>(null)

export function AuthProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<Me | null>(null)
  const [loading, setLoading] = useState(true)

  useEffect(() => {
    // A page reload loses the in-memory token; the refresh cookie restores the session.
    refreshSession()
      .then((ok) => (ok ? api<Me>('/auth/me').then(setMe) : null))
      .finally(() => setLoading(false))
  }, [])

  const value: Auth = {
    me,
    loading,
    can: (p) => !!me?.permissions?.includes(p),
    login: async (u, p) => {
      await apiLogin(u, p)
      setMe(await api<Me>('/auth/me'))
    },
    logout: async () => {
      await apiLogout()
      setMe(null)
    },
  }
  return <AuthContext value={value}>{children}</AuthContext>
}

export function useAuth() {
  const auth = useContext(AuthContext)
  if (!auth) throw new Error('useAuth outside AuthProvider')
  return auth
}
