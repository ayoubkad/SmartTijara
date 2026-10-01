import { Loader2 } from 'lucide-react';

export default function AuthLoading() {
  return (
    <div className="auth-experience auth-loading" role="status">
      <div className="flex items-center gap-3 text-sm">
        <Loader2 size={20} className="animate-spin" aria-hidden="true" />
        Chargement de votre espace…
      </div>
    </div>
  );
}
