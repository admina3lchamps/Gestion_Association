import { HttpErrorResponse, HttpInterceptorFn, HttpResponse } from '@angular/common/http';
import { catchError, tap, throwError } from 'rxjs';
import { dataWritten, isDataWrite, isItemWrite, itemWritten } from './utils/item-writes';

/**
 * Session expirée (401) : on recharge la page, le serveur redirige alors vers la connexion Microsoft 365.
 * Écriture réussie sur un élément qui peut être en favori : signalée (`utils/item-writes.ts`) pour que le bloc
 * « Favoris » affiché se relise ; écriture réussie sur des données métier : signalée de même au bouton « Annuler ».
 */
export const authInterceptor: HttpInterceptorFn = (req, next) =>
  next(req).pipe(
    tap((event) => {
      if (event instanceof HttpResponse && isItemWrite(req.method, req.url)) {
        itemWritten.next();
      }
      if (event instanceof HttpResponse && isDataWrite(req.method, req.url)) {
        dataWritten.next();
      }
    }),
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
