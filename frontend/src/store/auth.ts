import { reactive, computed } from 'vue'
import { clearSession, getStoredUser, getToken, setSession } from '@/api/request'
import type { LoginUser, Role } from '@/api/types'

interface AuthState {
  token: string | null
  user: LoginUser | null
}

const state = reactive<AuthState>({
  token: getToken(),
  user: getStoredUser<LoginUser>(),
})

// 40100 统一出口会广播该事件：同步清空内存态，避免守卫把 /login 重定向回 /chat
if (typeof window !== 'undefined') {
  window.addEventListener('yz-unauthorized', () => {
    state.token = null
    state.user = null
  })
}

export function useAuth() {
  const isLoggedIn = computed(() => !!state.token)
  const role = computed<Role | null>(() => state.user?.role ?? null)

  function setAuth(token: string, user: LoginUser) {
    setSession(token, user)
    state.token = token
    state.user = user
  }

  function logout() {
    clearSession()
    state.token = null
    state.user = null
    window.location.hash = '#/login'
  }

  function hasRole(...roles: Role[]): boolean {
    return !!state.user && roles.includes(state.user.role)
  }

  return { state, isLoggedIn, role, setAuth, logout, hasRole }
}
