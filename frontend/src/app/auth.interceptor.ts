import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { catchError, throwError } from 'rxjs';

/**
 * Session expirée (401) : on recharge la page, le serveur redirige alors vers la connexion Microsoft 365.
 */
export const authInterceptor: HttpInterceptorFn = (req, next) =>
  next(req).pipe(
    catchError((err: unknown) => {
      if (err instanceof HttpErrorResponse && err.status === 401) {
        // Documents et Photos : c'est la session Microsoft (jeton de SharePoint) qui a expiré, pas celle de l'application
        if (req.url.includes('/sharepoint') || req.url.includes('/photos')) {
          window.location.assign('/oauth2/authorization/azure');
        } else {
          window.location.reload();
        }
      }
      return throwError(() => err);
    })
  );
