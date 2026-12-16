import { HttpErrorResponse, HttpInterceptorFn, HttpResponse } from '@angular/common/http';
import { catchError, finalize, tap, throwError } from 'rxjs';
import { dataWritten, isDataWrite, isItemWrite, itemWritten } from './utils/item-writes';
import { readEnded, readFailed, readStarted } from './utils/screen-refresh';

/**
 * Session expirée (401) : on recharge la page, le serveur redirige alors vers la connexion Microsoft 365.
 * Écriture réussie sur un élément qui peut être en favori : signalée (`utils/item-writes.ts`) pour que le bloc
 * « Favoris » affiché se relise ; écriture réussie sur des données métier : signalée de même au bouton « Annuler ».
 * Lecture (GET) : suivie de son départ à sa fin — réponse, échec ou abandon — pour que l'actualisation de l'écran
 * (`utils/screen-refresh.ts`) sache quand tout ce qu'elle a demandé est arrivé, et si une lecture est restée sans
 * réponse (réseau coupé, serveur en panne).
 */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const read = req.method === 'GET';
  if (read) {
    readStarted();
  }
  return next(req).pipe(
    tap((event) => {
      if (event instanceof HttpResponse && isItemWrite(req.method, req.url)) {
        itemWritten.next();
      }
      if (event instanceof HttpResponse && isDataWrite(req.method, req.url)) {
        dataWritten.next(req.url);
      }
    }),
    catchError((err: unknown) => {
      if (read && err instanceof HttpErrorResponse && (err.status === 0 || err.status >= 500)) {
        readFailed(err.status === 0);
      }
      if (err instanceof HttpErrorResponse && err.status === 401) {
        // Documents et Photos : c'est la session Microsoft (jeton de SharePoint) qui a expiré, pas celle de l'application
        if (req.url.includes('/sharepoint') || req.url.includes('/photos')) {
          window.location.assign('/oauth2/authorization/azure');
        } else {
          window.location.reload();
        }
      }
      return throwError(() => err);
    }),
    finalize(() => {
      if (read) {
        readEnded();
      }
    })
  );
};
