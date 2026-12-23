import { Pipe, PipeTransform } from '@angular/core';
import { plural } from '../utils/typography';

@Pipe({ name: 'plural', standalone: true })
export class PluralPipe implements PipeTransform {
  transform(n: number, singular: string, multiple?: string): string {
    return plural(n, singular, multiple);
  }
}
