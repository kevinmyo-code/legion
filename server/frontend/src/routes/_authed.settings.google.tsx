import { createFileRoute } from '@tanstack/react-router'

import { GoogleScreen } from '@/screens/settings/google'

export const Route = createFileRoute('/_authed/settings/google')({
  component: GoogleScreen,
})
